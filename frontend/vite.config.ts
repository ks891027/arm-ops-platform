import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// In dev the browser only talks to Vite; Vite forwards API and WebSocket
// traffic to the Spring Boot backend, so no CORS setup is needed.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      "/api": "http://localhost:8081",
      "/ws": { target: "ws://localhost:8081", ws: true },
    },
  },
});
