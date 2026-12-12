package cn.edu.fudan.campus.m3;

import static org.junit.jupiter.api.Assertions.*;

import cn.edu.fudan.campus.common.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@SpringJUnitConfig(NotificationCenterTest.Config.class)
class NotificationCenterTest {
  @Configuration
  @EnableTransactionManagement
  @Import(NotificationCenter.class)
  static class Config {
    @Bean DataSource source() {
      var ds = new DriverManagerDataSource(
          "jdbc:h2:mem:mail_center;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
      new ResourceDatabasePopulator(
          new ClassPathResource("db/migration/V1__workorders.sql"),
          new ClassPathResource("db/migration/V3__external_notifications.sql"),
          new ClassPathResource("db/migration/V4__notification_delivery.sql")).execute(ds);
      return ds;
    }
    @Bean JdbcTemplate jdbc(DataSource ds) { return new JdbcTemplate(ds); }
    @Bean DataSourceTransactionManager tx(DataSource ds) { return new DataSourceTransactionManager(ds); }
  }

  @Autowired NotificationCenter center;
  @Autowired JdbcTemplate db;
  final String user = Ids.uuid();
  final NotificationCenter.Event event = new NotificationCenter.Event(
      "MAINTENANCE_CANCELLED:" + Ids.uuid(), user, "student@campus.test", "维修取消");

  @BeforeEach void clear() {
    db.update("DELETE FROM notification_audit_events");
    db.update("DELETE FROM notifications");
  }

  @Test void replaysAreIdempotentAndReadRequiresTheOwner() {
    center.receive(event);
    center.receive(event);
    assertEquals(1,center.inbox(user).size());
    String id = (String)center.inbox(user).getFirst().get("id");
    assertEquals(409,assertThrows(Api.Failure.class, () -> center.receive(
        new NotificationCenter.Event(event.eventId(),user,event.email(),"另一个消息"))).status);
    assertTrue(center.inbox(Ids.uuid()).isEmpty());
    assertEquals(404,assertThrows(Api.Failure.class,()->center.markRead(Ids.uuid(),id)).status);
    center.markRead(user,id);
    center.markRead(user,id);
    assertEquals(true,center.inbox(user).getFirst().get("is_read"));
    assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM notification_audit_events",Integer.class));
  }

  @Test void concurrentReplaysCreateOnlyOneMessage() throws Exception {
    try (var pool = Executors.newFixedThreadPool(4)) {
      var jobs = new ArrayList<Future<?>>();
      for (int i=0; i<8; i++) jobs.add(pool.submit(()->center.receive(event)));
      for (var job : jobs) job.get(10,TimeUnit.SECONDS);
    }
    assertEquals(1,center.inbox(user).size());
    assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM notification_audit_events",Integer.class));
  }

  @Test void abandonedClaimExpiresAndOldSenderCannotOverwriteNewResult() {
    center.receive(event);
    String id = center.pending().getFirst();
    var abandoned = center.claim(id).orElseThrow();
    assertTrue(center.claim(id).isEmpty());
    db.update("UPDATE notifications SET next_attempt=CURRENT_TIMESTAMP");
    var current = center.claim(id).orElseThrow();
    center.finish(current,true);
    center.finish(abandoned,false);
    assertEquals("SENT",center.inbox(user).getFirst().get("mail_state"));
    assertThrows(Api.Failure.class, () -> center.retry(user,id));
  }

  @Test void failedMailStopsAtTenAndCanBeRetriedWithoutDuplicatingInbox() {
    center.receive(event);
    String id = center.pending().getFirst();
    var sender = new JavaMailSenderImpl() {
      int attempts;
      @Override public void send(SimpleMailMessage... messages) {
        if (++attempts <= 10) throw new MailSendException("private transport detail");
      }
    };
    var mailer = new NotificationMailer(center,sender,"test@campus.test");
    for (int i=1;i<=10;i++) {
      db.update("UPDATE notifications SET next_attempt=CURRENT_TIMESTAMP");
      mailer.deliver();
      assertEquals(i,sender.attempts);
      assertEquals(i==10 ? "FAILED":"PENDING", center.inbox(user).getFirst().get("mail_state"));
    }
    assertFalse(center.failures().getFirst().toString().contains("private"));
    assertFalse(center.failures().getFirst().containsKey("email"));
    center.retry(Ids.uuid(),id);
    assertThrows(Api.Failure.class, () -> center.retry(user,id));
    mailer.deliver();
    assertEquals("SENT",center.inbox(user).getFirst().get("mail_state"));
    assertEquals(1,center.inbox(user).size());
  }
}
