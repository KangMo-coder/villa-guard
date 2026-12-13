import styles from "./EventCard.module.css";

export const ReviewEntry = ({ state, text }) => (
  <div className={styles.reviewEntry} data-review-state={state}>
    <dt>
      <span className={styles.reviewDot} aria-hidden="true" />
      운영자 검토
    </dt>
    <dd>{text}</dd>
  </div>
);
