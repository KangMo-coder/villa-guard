import { telegramStatuses } from "../labels.js";
import styles from "./TelegramSettingsPage.module.css";

export function TelegramIcon({ className }) {
  return (
    <span className={className ? `${styles.telegramIcon} ${className}` : styles.telegramIcon} aria-hidden="true">
      <svg viewBox="0 0 24 24" fill="currentColor">
        <path d="M21.7 3.8a1 1 0 0 0-1.05-.14L2.9 10.5a1 1 0 0 0 .06 1.89l4.58 1.51 1.73 5.42a1 1 0 0 0 1.67.4l2.42-2.45 3.87 2.85a1 1 0 0 0 1.57-.61l3.2-14.75a1 1 0 0 0-.3-.96ZM9.07 12.75l8.45-5.32-6.72 6.24-.4 3.03-1.33-3.95Z" />
      </svg>
    </span>
  );
}

export function TelegramStatusBadge({ status }) {
  return (
    <span className={`${styles.status} ${styles[status] || ""}`} role="status">
      {telegramStatuses[status] || "확인 필요"}
    </span>
  );
}
