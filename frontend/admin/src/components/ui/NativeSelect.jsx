export function NativeSelect({ children, ...props }) {
  return <span className="native-select"><select {...props}>{children}</select><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="m7 10 5 5 5-5" /></svg></span>
}
