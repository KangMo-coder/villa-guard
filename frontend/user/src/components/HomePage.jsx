import { Link } from "react-router";
import { getHome } from "../api/home.js";
import common from "../common.module.css";
import { useResource } from "../hooks/useResource.js";
import { formatTime, label, verdicts } from "../labels.js";
import { unansweredEventsPath } from "../lib/eventLinks.js";
import { EventCard } from "./EventCard.jsx";
import styles from "./HomePage.module.css";
import eventStyles from "./EventCard.module.css";
import { ReviewEntry } from "./ReviewEntry.jsx";
import { Icon } from "./Icon.jsx";
import { StatusPanel } from "./StatusPanel.jsx";
import { TelegramIcon, TelegramStatusBadge } from "./TelegramPresentation.jsx";
import { Card } from "./ui/card.jsx";

export const HomePage = () => {
  const { data, loading, error, reload } = useResource(getHome);
  const unansweredEvents = data?.unanswered_events?.slice(0, 1) ?? [];

  return (
    <main id="main" className={common.page}>
      <header className={styles.pageHeading}>
        <h1 id="page-title" className={common.pageTitle} tabIndex={-1}>
          내 세대 현황
        </h1>
        {data && (
          <div className={styles.unit}>
            <span className={styles.unitIcon}><Icon name="home" size={14} /></span>
            <span className={styles.buildingName}>{data.unit.building_name}</span>
            <span className={styles.unitNumber}>{data.unit.name}</span>
          </div>
        )}
      </header>

      <div className={styles.homeContent}>
        <StatusPanel
          loading={loading}
          error={error}
          errorTitle="세대 현황을 불러오지 못했어요"
          errorDescription={error?.message}
          onRetry={reload}
        />

        {data && (
          <>
            <section aria-labelledby="home-unconfirmed">
              <Card className={styles.eventGroup}>
                <div className={`${styles.cardHeader} ${styles.eventGroupHeading}`}>
                  <span className={styles.cardIcon}><Icon name="inbox" size={20} /></span>
                  <h2 id="home-unconfirmed">응답 대기 알림</h2>
                  <span className={styles.eventCount}>{data.unconfirmed_count}건</span>
                </div>
                {unansweredEvents.map((event) => (
                  <EventCard key={event.event_id} event={event} summary returnTo="/home" />
                ))}
                {data.unconfirmed_count > unansweredEvents.length && (
                  <Link to={unansweredEventsPath} className={styles.cardAction}>
                    그 외 {data.unconfirmed_count - unansweredEvents.length}건
                    <Icon name="chevron" size={16} />
                  </Link>
                )}
                {data.unconfirmed_count === 0 && (
                  <div className={styles.eventEmpty}>
                    <p className={styles.meta}>미응답 이벤트가 없어요.</p>
                  </div>
                )}
              </Card>
            </section>

            <section aria-labelledby="home-recent">
              <Card className={styles.eventGroup}>
                <div className={`${styles.cardHeader} ${styles.eventGroupHeading}`}>
                  <span className={styles.cardIcon}><Icon name="bell" size={20} /></span>
                  <h2 id="home-recent">최근 알림</h2>
                  <span className={styles.eventCount}>{data.recent_events.length}건</span>
                </div>
                {data.recent_events[0] && (
                  <EventCard event={data.recent_events[0]} summary returnTo="/home" />
                )}
                {data.recent_events.length > 1 && (
                  <Link to="/events" state={{ returnTo: "/home" }} className={styles.cardAction}>
                    그 외 {data.recent_events.length - 1}건
                    <Icon name="chevron" size={16} />
                  </Link>
                )}
                {data.recent_events.length === 0 && (
                  <div className={styles.eventEmpty}>
                    <p className={styles.meta}>최근 알림이 없어요.</p>
                  </div>
                )}
              </Card>
            </section>

            <section
              className={`${styles.summaryCard} ${styles.reviewCard}`}
              aria-labelledby="home-review"
            >
              <div className={styles.cardHeader}>
                <span className={styles.cardIcon}>
                  <Icon name="check" size={20} />
                </span>
                <h2 id="home-review">최근 운영자 검토 결과</h2>
              </div>
              {data.latest_review ? (
                <>
                  <div className={styles.reviewResult}>
                    <dl className={eventStyles.eventStates}>
                      <ReviewEntry
                        state="complete"
                        text={label(verdicts, data.latest_review.verdict)}
                      />
                    </dl>
                    <p className={`${styles.meta} ${styles.reviewMeta}`}>
                      <span>{data.latest_review.zone_name}</span>
                      <span>
                        <time dateTime={data.latest_review.reviewed_at}>
                          {formatTime(data.latest_review.reviewed_at)}
                        </time>{" "}
                        검토
                      </span>
                    </p>

                  </div>
                  <Link
                    to={`/events/${data.latest_review.event_id}`}
                    state={{ returnTo: "/home" }}
                    className={styles.cardAction}
                  >
                    검토 상세 보기 <Icon name="chevron" size={16} />
                  </Link>
                </>
              ) : (
                <p className={styles.meta}>아직 검토 결과가 없어요.</p>
              )}
            </section>

            <section
              className={styles.summaryCard}
              aria-labelledby="home-telegram"
            >
              <div className={styles.cardHeader}>
                <TelegramIcon className={styles.telegramIcon} />
                <h2 id="home-telegram">텔레그램 연결</h2>
                <TelegramStatusBadge status={data.telegram.status} />
              </div>
              {data.telegram.status === "LINKED" && data.telegram.linked_at && (
                <p className={styles.meta}>
                  연결 시각{" "}
                  <time dateTime={data.telegram.linked_at}>
                    {formatTime(data.telegram.linked_at)}
                  </time>
                </p>
              )}
              {data.telegram.status === "PENDING" &&
                data.telegram.expires_at && (
                  <p className={styles.meta}>
                    링크 만료{" "}
                    <time dateTime={data.telegram.expires_at}>
                      {formatTime(data.telegram.expires_at)}
                    </time>
                  </p>
                )}
              <Link to="/settings/telegram" className={styles.cardAction}>
                텔레그램 설정 <Icon name="chevron" size={16} />
              </Link>
            </section>
          </>
        )}
      </div>
    </main>
  );
};
