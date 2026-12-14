import { useCallback, useRef, useState } from "react";
import { Link, useLocation, useParams } from "react-router";
import { getEvent, saveResponse } from "../api/events.js";
import { useResource } from "../hooks/useResource.js";
import {
  actions,
  formatTime,
  label,
  reportStatuses,
  responses,
  verdicts,
} from "../labels.js";
import common from "../common.module.css";
import styles from "./EventDetailPage.module.css";
import { Button } from "./Button.jsx";
import { Icon } from "./Icon.jsx";
import { ClipPlayer } from "./ClipPlayer.jsx";
import { StatusPanel } from "./StatusPanel.jsx";
import { LevelBadge } from "./LevelBadge.jsx";
import { Card, CardContent, CardHeader, CardTitle } from "./ui/card.jsx";
import { ReportDescription } from "./ReportDescription.jsx";

const DetailContent = ({ initialEvent, reload, onResponseLocked }) => {
  const [event, setEvent] = useState(initialEvent);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [error, setError] = useState(null);
  const locked = useRef(false);

  const respond = async (response) => {
    if (locked.current || responseLocked) return;

    locked.current = true;
    setBusy(true);
    setError(null);
    setMessage("");
    try {
      const result = await saveResponse(event.event_id, response);
      setEvent((oldEvent) => ({ ...oldEvent, ...result }));
      setMessage("응답이 저장됐어요.");
    } catch (requestError) {
      if (requestError.code === "RESPONSE_LOCKED") {
        onResponseLocked(requestError.message);
      } else {
        setError(requestError);
      }
    } finally {
      locked.current = false;
      setBusy(false);
    }
  };

  const response = event.current_response?.response;
  const responseLocked = Boolean(event.response_locked || event.report_status || event.report);
  const hasPhoneActions = response === "SUSPICIOUS";
  const hasDirectResponse = response === "SUSPICIOUS" || response === "UNSURE";

  return (
    <>
      <ClipPlayer event={event} onRefresh={reload} />

      <Card className={styles.detailCard}>
        <CardHeader className={styles.cardHeader}>
          <div className={styles.sectionHeading}>
            <CardTitle className={styles.sectionTitle}>감지 정보</CardTitle>
            <LevelBadge level={event.level} />
          </div>
          <p className={styles.zoneName}>{event.zone_name}</p>
          <time className={styles.eventTime} dateTime={event.started_at}>
            {formatTime(event.started_at)} 감지
          </time>
        </CardHeader>
        <CardContent className={styles.cardContent}>
          <dl className={styles.information}>
            <div>
              <dt>감지 행동</dt>
              <dd>{label(actions, event.action)}</dd>
            </div>
            <div>
              <dt>감시 영역</dt>
              <dd>{event.zone_type === "COMMON" ? "공용" : "세대 전용"}</dd>
            </div>
            <div>
              <dt>내 열람</dt>
              <dd>완료</dd>
            </div>
            <div>
              <dt>세대 응답</dt>
              <dd>{event.confirmed ? "확인 완료" : "미확인"}</dd>
            </div>
            <div>
              <dt>오탐 신고</dt>
              <dd>
                {event.report_status
                  ? label(reportStatuses, event.report_status)
                  : "없음"}
              </dd>
            </div>
          </dl>
        </CardContent>
      </Card>

      {!responseLocked && (
        <Card className={styles.responseCard}>
          <CardHeader className={styles.cardHeader}>
            <CardTitle className={styles.sectionTitle}>
              어떤 상황인가요?
            </CardTitle>
          </CardHeader>
          <CardContent className={styles.cardContent}>
            {response && !hasDirectResponse && (
              <p className={styles.currentResponse}>
                내 응답 · {label(responses, response)}
              </p>
            )}
            <div className={styles.responseButtons}>
              <Button
                variant={response === "SUSPICIOUS" ? "selected" : "secondary"}
                className={styles.responseOption}
                aria-pressed={response === "SUSPICIOUS"}
                disabled={busy}
                onClick={() => respond("SUSPICIOUS")}
              >
                <span className={styles.responseOptionIndicator} aria-hidden="true" />
                <span className={styles.responseOptionContent}>
                  <span className={styles.responseOptionLabel}>실제 의심 상황이에요</span>
                  <span className={styles.responseOptionDescription}>
                    위험하거나 수상한 행동이 보였어요.
                  </span>
                </span>
              </Button>
              <Button
                variant={response === "UNSURE" ? "selected" : "secondary"}
                className={styles.responseOption}
                aria-pressed={response === "UNSURE"}
                disabled={busy}
                onClick={() => respond("UNSURE")}
              >
                <span className={styles.responseOptionIndicator} aria-hidden="true" />
                <span className={styles.responseOptionContent}>
                  <span className={styles.responseOptionLabel}>잘 모르겠어요</span>
                  <span className={styles.responseOptionDescription}>
                    지금은 상황을 판단하기 어려워요.
                  </span>
                </span>
              </Button>
            </div>
            {busy && (
              <p role="status" className={styles.helpText}>
                응답을 저장하고 있어요…
              </p>
            )}
            {message && (
              <p className={styles.successMessage} role="status">
                <Icon name="check" size={18} />
                {message}
              </p>
            )}
            {error && (
              <p className={styles.errorMessage} role="alert">
                {error.message}
              </p>
            )}
          </CardContent>
        </Card>
      )}

      {hasPhoneActions && (
        <Card className={styles.contactCard}>
          <CardHeader className={styles.cardHeader}>
            <CardTitle className={styles.sectionTitle}>긴급 연락</CardTitle>
            <p className={styles.contactNotice}>
              안전한 곳으로 이동한 뒤 연락해 주세요.
            </p>
          </CardHeader>
          <CardContent className={styles.cardContent}>
            <div className={styles.contactActions}>
              <Button asChild variant="danger">
                <a href="tel:112">112에 전화하기</a>
              </Button>
              {import.meta.env.VITE_OPERATOR_PHONE ? (
                <Button asChild variant="secondary">
                  <a href={`tel:${import.meta.env.VITE_OPERATOR_PHONE}`}>
                    운영자에게 전화하기
                  </a>
                </Button>
              ) : (
                <div className={styles.contactInfo}>
                  <span>운영자 연락처</span>
                  <span>계정 등록 안내에서 확인</span>
                </div>
              )}
            </div>
          </CardContent>
        </Card>
      )}

      {(!responseLocked || event.report) && (
        <Card className={styles.reportCard}>
          <CardHeader className={`${styles.cardHeader} ${styles.reportHeading}`}>
            <div>
              <CardTitle className={styles.sectionTitle}>오탐 신고</CardTitle>
              {!event.report && <p className={styles.reportHelp}>잘못 감지된 알림을 신고해 주세요.</p>}
            </div>
            {busy ? (
              <Button variant="secondary" className={styles.reportAction} disabled>
                응답 저장 중…
              </Button>
            ) : !responseLocked ? (
              <Button asChild variant="secondary" className={styles.reportAction}>
                <Link to={`/events/${event.event_id}/report`}>
                  오탐 신고하기
                  <Icon name="chevron" size={18} />
                </Link>
              </Button>
            ) : null}
          </CardHeader>
          {event.report && (
            <CardContent className={styles.cardContent}>
              <ReportDescription detail={event.report.detail} />
            </CardContent>
          )}
        </Card>
      )}

      {event.verdict && (
        <Card className={styles.verdictCard}>
          <CardHeader className={styles.cardHeader}>
            <CardTitle className={styles.sectionTitle}>
              운영자 검토 결과
            </CardTitle>
            <p className={styles.verdictTitle}>
              {label(verdicts, event.verdict.verdict)}
            </p>
          </CardHeader>
          <CardContent className={styles.cardContent}>
            {event.verdict.note && (
              <div className={styles.verdictReason}>
                <span className={styles.verdictLabel}>판정 근거</span>
                <p className={styles.verdictNote}>{event.verdict.note}</p>
              </div>
            )}
            <div className={styles.verdictTime}>
              <span className={styles.verdictLabel}>검토 시각</span>
              <time dateTime={event.verdict.created_at}>
                {formatTime(event.verdict.created_at)}
              </time>
            </div>
          </CardContent>
        </Card>
      )}
    </>
  );
};

export const EventDetailPage = () => {
  const { eventId } = useParams();
  const location = useLocation();
  const fromHome = location.state?.returnTo === "/home";
  const [responseNotice, setResponseNotice] = useState(null);
  const load = useCallback((signal) => getEvent(eventId, signal), [eventId]);
  const { data, error, loading, reload } = useResource(load);
  const handleResponseLocked = (message) => {
    setResponseNotice({ eventId, message });
    reload();
  };

  return (
    <main id="main" className={`${common.page} ${styles.detailPage}`}>
      <Link to={fromHome ? "/home" : "/events"} className={common.backLink}>
        <Icon name="arrow" size={18} />
        {fromHome ? "홈" : "알림 내역"}
      </Link>
      <h1 id="page-title" className={`${common.pageTitle} ${styles.pageTitle}`} tabIndex={-1}>
        이벤트 상세
      </h1>
      {location.state?.notice && <p role="status">{location.state.notice}</p>}
      {responseNotice?.eventId === eventId && (
        <p role="alert">{responseNotice.message}</p>
      )}
      <StatusPanel loading={loading} error={error} onRetry={reload}>
        {data && <DetailContent initialEvent={data} reload={reload} onResponseLocked={handleResponseLocked} />}
      </StatusPanel>
    </main>
  );
};
