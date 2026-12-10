import styles from "./pagination.module.css";

export function Pagination({ currentPage, totalPages, onPageChange }) {
  const visiblePages = Array.from(
    { length: Math.min(3, totalPages) },
    (_, index) => Math.min(Math.max(1, currentPage - 1), Math.max(1, totalPages - 2)) + index,
  );

  return (
    <nav className={styles.pagination} aria-label="알림 페이지">
      <ul className={styles.content}>
        <li>
          <button
            type="button"
            className={styles.direction}
            disabled={currentPage === 1}
            onClick={() => onPageChange(currentPage - 1)}
            aria-label="이전 페이지"
          >
            <span aria-hidden="true">‹</span> 이전
          </button>
        </li>
        {visiblePages[0] > 1 && (
          <li className={styles.ellipsis} aria-hidden="true">…</li>
        )}
        {visiblePages.map((page) => (
          <li key={page}>
            <button
              type="button"
              className={styles.page}
              aria-label={`${page}페이지`}
              aria-current={page === currentPage ? "page" : undefined}
              onClick={() => onPageChange(page)}
            >
              {page}
            </button>
          </li>
        ))}
        {visiblePages.at(-1) < totalPages && (
          <li className={styles.ellipsis} aria-hidden="true">…</li>
        )}
        <li>
          <button
            type="button"
            className={styles.direction}
            disabled={currentPage === totalPages}
            onClick={() => onPageChange(currentPage + 1)}
            aria-label="다음 페이지"
          >
            다음 <span aria-hidden="true">›</span>
          </button>
        </li>
      </ul>
    </nav>
  );
}
