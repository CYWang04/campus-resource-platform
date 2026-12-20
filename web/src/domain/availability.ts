export const availabilityLabels: Record<string, string> = {
  AVAILABLE: "当前可用",
  RESOURCE_INACTIVE: "资源已停用",
  OUTSIDE_OPEN_HOURS: "不在开放时段",
  MAINTENANCE: "维修中",
  ROOM_APPLICATION: "整教室占用",
  NO_AVAILABLE_SEATS: "暂无可用座位",
  RESERVATION_CONFLICT: "该时段已预约",
};
export function availabilityLabel(available: boolean, reason?: string) {
  return reason && availabilityLabels[reason]
    ? availabilityLabels[reason]
    : available
      ? "当前可用"
      : reason || "暂不可用";
}
