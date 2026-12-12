package cn.edu.fudan.campus.m1;

import cn.edu.fudan.campus.common.Api;
import cn.edu.fudan.campus.common.Identity;
import cn.edu.fudan.campus.m1.resource.ResourceAllocation;
import cn.edu.fudan.campus.m1.resource.ResourceAllocation.Effect;
import cn.edu.fudan.campus.m1.resource.ResourceAvailability;
import cn.edu.fudan.campus.m1.resource.ResourceCatalog;
import cn.edu.fudan.campus.m1.resource.ResourceCatalog.RoomInput;
import cn.edu.fudan.campus.m1.resource.ResourceCatalog.SeatInput;
import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.web.bind.annotation.*;

@RestController
public class Resources {
  private final Identity identity;
  private final ResourceAvailability availability;
  private final ResourceCatalog catalog;
  private final ResourceAllocation allocation;
  private final CheckInCodes codes;

  public Resources(Identity identity, ResourceAvailability availability, ResourceCatalog catalog,
      ResourceAllocation allocation, CheckInCodes codes) {
    this.identity = identity;
    this.availability = availability;
    this.catalog = catalog;
    this.allocation = allocation;
    this.codes = codes;
  }

  @GetMapping("/api/v1/rooms")
  public Object rooms(@RequestHeader(value = "Authorization", required = false) String auth,
      @RequestParam(required = false) String building, @RequestParam(required = false) String powerType,
      @RequestParam(required = false) Instant startAt, @RequestParam(required = false) Instant endAt) {
    var actor = identity.require(auth, "resources:read");
    return Api.ok(availability.rooms(actor, building, powerType, startAt, endAt));
  }

  @GetMapping("/api/v1/rooms/{id}/seats")
  public Object seats(@RequestHeader(value = "Authorization", required = false) String auth,
      @PathVariable String id, @RequestParam(required = false) Instant startAt,
      @RequestParam(required = false) Instant endAt, @RequestParam(required = false) String powerType) {
    var actor = identity.require(auth, "resources:read");
    return Api.ok(availability.seats(actor, id, startAt, endAt, powerType));
  }

  @GetMapping("/api/v1/rooms/{id}/availability")
  public Object availability(@RequestHeader(value = "Authorization", required = false) String auth,
      @PathVariable String id) {
    var actor = identity.require(auth, "resources:read");
    return Api.ok(availability.current(actor, id));
  }

  @GetMapping("/api/v1/rooms/{id}/check-in-code")
  public Object checkinCode(@RequestHeader(value = "Authorization", required = false) String auth,
      @PathVariable String id) {
    identity.require(auth, "resources:manage");
    catalog.requireRoom(id);
    return Api.ok(codes.today(id));
  }

  @GetMapping("/api/v1/admin/rooms")
  public Object adminRooms(@RequestHeader(value = "Authorization", required = false) String auth) {
    identity.require(auth, "resources:manage");
    return Api.ok(catalog.rooms());
  }

  @GetMapping("/api/v1/admin/rooms/{id}/seats")
  public Object adminSeats(@RequestHeader(value = "Authorization", required = false) String auth,
      @PathVariable String id) {
    identity.require(auth, "resources:manage");
    return Api.ok(catalog.seats(id));
  }

  @PostMapping("/api/v1/admin/rooms")
  public Object createRoom(@RequestHeader(value = "Authorization", required = false) String auth,
      @Valid @RequestBody RoomInput input) {
    var actor = identity.require(auth, "resources:manage");
    return Api.ok(catalog.createRoom(actor.id(), input));
  }

  @PutMapping("/api/v1/admin/rooms/{id}")
  public Object updateRoom(@RequestHeader(value = "Authorization", required = false) String auth,
      @PathVariable String id, @Valid @RequestBody RoomInput input) {
    var actor = identity.require(auth, "resources:manage");
    return Api.ok(catalog.updateRoom(actor.id(), id, input));
  }

  @PostMapping("/api/v1/admin/seats")
  public Object createSeat(@RequestHeader(value = "Authorization", required = false) String auth,
      @Valid @RequestBody SeatInput input) {
    var actor = identity.require(auth, "resources:manage");
    return Api.ok(catalog.createSeat(actor.id(), input));
  }

  @PutMapping("/api/v1/admin/seats/{id}")
  public Object updateSeat(@RequestHeader(value = "Authorization", required = false) String auth,
      @PathVariable String id, @Valid @RequestBody SeatInput input) {
    var actor = identity.require(auth, "resources:manage");
    return Api.ok(catalog.updateSeat(actor.id(), id, input));
  }

  @PutMapping("/internal/v1/resource-effects/{sourceType}/{sourceId}")
  public Object effect(@RequestHeader(value = "X-Service-Key", required = false) String key,
      @PathVariable String sourceType, @PathVariable String sourceId, @Valid @RequestBody Effect e)
      throws Exception {
    identity.internal(key);
    return Api.ok(allocation.apply(sourceType, sourceId, e));
  }
}
