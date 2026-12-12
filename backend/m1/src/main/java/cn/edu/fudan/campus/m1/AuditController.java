package cn.edu.fudan.campus.m1;

import cn.edu.fudan.campus.common.*;
import cn.edu.fudan.campus.common.AuditTrail.*;
import cn.edu.fudan.campus.m1.resource.ResourceHistory;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.*;

@RestController
public class AuditController {
  private final Identity identity;
  private final ResourceHistory history;
  private final RestClient applications;
  private final RestClient delivery;

  public AuditController(Identity identity, ResourceHistory history,
      @Value("${campus.identity-url}") String m2, @Value("${campus.notification-url}") String m3) {
    this.identity = identity;
    this.history = history;
    this.applications = client(m2);
    this.delivery = client(m3);
  }

  private RestClient client(String url) {
    var factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(2000);
    factory.setReadTimeout(3500);
    return RestClient.builder().baseUrl(url).requestFactory(factory).build();
  }

  @GetMapping("/api/v1/admin/audit-trails/{kind}/{id}")
  public Object trace(@RequestHeader(value="Authorization",required=false) String auth,
      @PathVariable ResourceHistory.Kind kind, @PathVariable String id) {
    identity.require(auth,"audit:read");
    id = Ids.uuid(id);
    var local = history.lookup(kind,id);
    var events = new ArrayList<>(local.events());
    var sources = new LinkedHashMap<String,String>();
    var missing = new ArrayList<String>();
    boolean limited = local.truncated();
    sources.put("M1", events.isEmpty() ? "NO_RECORD" : "OK");
    if (events.isEmpty()) missing.add(id);
    sources.put("M2","NOT_APPLICABLE");
    if (!local.applications().isEmpty()) {
      var segment = fetch(applications, "applications", new Applications(local.applications()), auth);
      limited |= collect("M2",segment,sources,events,missing);
    }
    // Use outbox keys, including legacy ones. A skipped reminder has no corresponding inbox row.
    var keys = events.stream().filter(e -> "NOTICE_TASK".equals(e.kind()) && !"SKIPPED".equals(e.status()) && !"FAILED".equals(e.status()))
        .map(Event::reference).distinct().toList();
    sources.put("M3","NOT_APPLICABLE");
    if (local.orderId()!=null || !keys.isEmpty()) {
      limited |= keys.size()>100;
      var segment = fetch(delivery,"delivery",
          new Delivery(local.orderId(),keys.stream().limit(100).toList()),auth);
      limited |= collect("M3",segment,sources,events,missing);
    }
    events.sort(Comparator.comparing(Event::at));
    return Api.ok(new Report(events, sources, missing.stream().distinct().toList(), limited));
  }

  private Segment fetch(RestClient client, String path, Object body, String auth) {
    try {
      return client.post().uri("/internal/v1/audit/" + path)
          .header("Authorization",auth).header("X-Service-Key",identity.key())
          .header("X-Request-Id",Trace.id()).body(body).retrieve().body(Segment.class);
    } catch (HttpClientErrorException.Unauthorized e) {
      throw Api.fail(401,"UNAUTHENTICATED","会话已失效");
    } catch (HttpClientErrorException.Forbidden e) {
      throw Api.fail(403,"FORBIDDEN","无法授权读取审计记录");
    } catch (RestClientException e) {
      return null;
    }
  }

  private boolean collect(String name, Segment segment, Map<String,String> sources,
      List<Event> events, List<String> missing) {
    if (segment==null || segment.events()==null || segment.missingIds()==null
        || segment.events().stream().anyMatch(e -> e==null || e.at()==null || !name.equals(e.service()))) {
      sources.put(name,"UNAVAILABLE");
      return false;
    }
    events.addAll(segment.events());
    missing.addAll(segment.missingIds());
    sources.put(name, segment.events().isEmpty() ? "NO_RECORD" :
        segment.missingIds().isEmpty() ? "OK" : "PARTIAL");
    return segment.truncated();
  }
}
