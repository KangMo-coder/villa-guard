import { Link } from "react-router";
import { getHome } from "../api/home.js";
import common from "../common.module.css";
import { useResource } from "../hooks/useResource.js";
import { formatTime, label, telegramStatuses, verdicts } from "../labels.js";
import { unviewedEventsPath } from "../lib/eventLinks.js";
import { EventCard } from "./EventCard.jsx";
import styles from "./HomePage.module.css";
import eventStyles from "./EventCard.module.css";
import { ReviewEntry } from "./ReviewEntry.jsx";
import { Icon } from "./Icon.jsx";
import { StatusPanel } from "./StatusPanel.jsx";
import { getEvents } from "../api/events.js";

// 요청을 취소할 수 있게 전달하는 값
const loadUnviewed = (signal) => {
  return getEvents({ page: 0, size: 1, viewed: false }, signal);
};

export const HomePage = () => {
  const { data, loading, error, reload } = useResource(getHome);
  const {
    data: unviewed,
    loading: unviewedLoading,
    error: unviewedError,
    reload: reloadUnviewed,
  } = useResource(loadUnviewed);
  const firstUnviewed = unviewed?.items[0];
  const unviewedCount = unviewed?.total_count ?? 0;
  const noUnviewed = unviewed?.total_count === 0;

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
            <section
              className={noUnviewed ? styles.summaryCard : styles.section}
              aria-labelledby="home-unviewed"
            >
              <div className={noUnviewed ? styles.cardHeader : styles.sectionHeading}>
                {noUnviewed && (
                  <span className={styles.cardIcon}>
                    <Icon name="inbox" size={20} />
                  </span>
                )}
                <h2 id="home-unviewed">
                  미확인 {unviewed && <span>{unviewedCount}건</span>}
                </h2>
              </div>
              <StatusPanel
                loading={unviewedLoading}
                error={unviewedError}
                errorTitle="미확인 알림을 불러오지 못했어요"
                errorDescription={unviewedError?.message}
                onRetry={reloadUnviewed}
              >
                {firstUnviewed ? (
                  <>
                    <EventCard event={firstUnviewed} />
                    {unviewedCount > 1 && (
                      <Link to={unviewedEventsPath} className={styles.sectionLink}>
                        그 외 {unviewedCount - 1}개 <Icon name="chevron" size={16} />
                      </Link>
                    )}
                  </>
                ) : (
                  <p className={styles.meta}>미확인 알림이 없어요.</p>
                )}
              </StatusPanel>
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
                    <p className={styles.meta}>
                      {data.latest_review.zone_name} ·{" "}
                      <time dateTime={data.latest_review.reviewed_at}>
                        {formatTime(data.latest_review.reviewed_at)}
                      </time>{" "}
                      검토
                    </p>

                  </div>
                  <Link
                    to={`/events/${data.latest_review.event_id}`}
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
                <span className={styles.cardIcon}>
                  <Icon name="bell" size={20} />
                </span>
                <h2 id="home-telegram">텔레그램 연결</h2>
                <span
                  className={styles.status}
                  data-status={data.telegram.status}
                >
                  {label(telegramStatuses, data.telegram.status)}
                </span>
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
