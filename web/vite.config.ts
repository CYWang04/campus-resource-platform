import { defineConfig, loadEnv } from "vite";
import vue from "@vitejs/plugin-vue";
export default defineConfig(({ mode }) => {
  // Compose exposes its Nginx gateway, not the three internal service ports.
  const gateway = loadEnv(
    mode,
    ".",
    "CAMPUS_",
  ).CAMPUS_API_PROXY_TARGET;
  const m1 = gateway || "http://127.0.0.1:8081";
  const m2 = gateway || "http://127.0.0.1:8082";
  const m3 = gateway || "http://127.0.0.1:8083";
  return {
    plugins: [vue()],
    server: {
      proxy: {
        "/api/v1/system/m1": m1,
        "/api/v1/system/m2": m2,
        "/api/v1/auth": m2,
        "/api/v1/directory": m2,
        "/api/v1/room-applications": m2,
        "/api/v1/rooms": m1,
        "/api/v1/reservations": m1,
        "/api/v1/reservation-policy": m1,
        "/api/v1/admin/rooms": m1,
        "/api/v1/admin/seats": m1,
        "/api/v1/admin/reservation-policy": m1,
        "/api/v1/admin/reservation-statistics": m1,
        "/api/v1/admin/resource-audit-events": m1,
        "/api/v1/admin/resource-sync-tasks": m1,
        "/api/v1/admin/audit-trails/": m1,
        "/api/v1": m3,
      },
    },
  };
});
