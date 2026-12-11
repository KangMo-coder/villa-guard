import { request } from "./client.js";

export const getAlertSettings = (signal) => {
  return request("/api/me/settings", { signal });
};

export const updateCautionAlert = (enabled) => {
  return request("/api/me/settings", {
    method: "PATCH",
    body: { caution_alert_enabled: enabled },
  });
};
