import styles from "./EventCard.module.css";
import { Link } from "react-router";
import {
  actions,
  formatTime,
  label,
  levels,
  reportStatuses,
  responses,
  verdicts,
} from "../labels.js";
import { LevelBadge } from "./LevelBadge.jsx";
import { Card } from "./ui/card.jsx";
import { Button } from "./Button.jsx";
import { ReviewEntry } from "./ReviewEntry.jsx";
import { Icon } from "./Icon.jsx";

export const EventCard = ({ event, summary = false, returnTo }) => {
  const detailPath = `/events/${event.event_id}`;
  const eventTime = formatTime(event.started_at);
  const detailLabel = `${event.zone_name} ${eventTime} 상세 보기`;
  const viewStatusLabel = event.viewed ? "열람 완료" : "미열람";
  const viewStatusBadge = (
    <span className={`${styles.viewStatus} ${event.viewed ? styles.viewedStatus : styles.unreadStatus}`}>
      {viewStatusLabel}
    </span>
  );

  if (summary) {
    return (
      <Link
        to={detailPath}
        state={returnTo ? { returnTo } : undefined}
        className={styles.summaryLink}
        aria-label={`${detailLabel}, ${label(levels, event.level)}, ${viewStatusLabel}`}
      >
        <span className={`${styles.cardHeader} ${styles.summaryBadges}`}>
          {viewStatusBadge}
          <span className={styles.summaryLevel}><LevelBadge level={event.level} /></span>
        </span>
        <span className={styles.summaryBody}>
          <span className={styles.summaryText}>
            <strong>{event.zone_name}</strong>
            <time className={styles.eventTime} dateTime={event.started_at}>{eventTime}</time>
          </span>
          <Icon name="chevron" size={16} />
        </span>
      </Link>
    );
  }

  const suspect = event.level === "SUSPECT";
  const titleId = `event-title-${event.event_id}`;
  const reviewStatus = event.report_status
    ? label(reportStatuses, event.report_status)
    : "아직 검토 결과가 없어요.";
  const review = event.verdict && event.report_status !== "PENDING"
    ? label(verdicts, event.verdict)
    : reviewStatus;
  const reviewState = event.report_status === "PENDING"
    ? "pending"
    : event.verdict || event.report_status === "REVIEWED" ? "complete" : "unreviewed";

  return (
    <Card
      className={styles.eventCard}
      role="article"
      aria-labelledby={titleId}
    >
      <div className={styles.cardHeader}>
        {viewStatusBadge}
        <LevelBadge level={event.level} />
      </div>

      <h2 id={titleId} className={styles.eventLocation}>{event.zone_name}</h2>
      <time className={styles.eventTime} dateTime={event.started_at}>
        {eventTime}
      </time>

      {!(suspect && event.action === "INTRUSION_ATTEMPT") && (
        <div className={styles.eventAction}>
          <span className={styles.actionIcon}><Icon name="activity" size={18} /></span>
          <span className={styles.actionInfo}>
            <span className={styles.actionLabel}>감지 행동</span>
            <strong>{label(actions, event.action)}</strong>
          </span>
        </div>
      )}

      <section className={styles.eventHistory} aria-labelledby={`${titleId}-history`}>
        <h3 id={`${titleId}-history`}>이벤트 확인 내역</h3>
        <dl className={styles.eventStates}>
          <div>
            <dt>내 응답</dt>
            <dd>{event.response ? label(responses, event.response) : "미응답"}</dd>
          </div>
          <ReviewEntry state={reviewState} text={review} />
        </dl>
      </section>

      <Button asChild variant="secondary" className={styles.cardLink}>
        <Link
          to={detailPath}
          aria-label={detailLabel}
        >
          상세 보기 <Icon name="chevron" size={18} />
        </Link>
      </Button>
    </Card>
  );
};
