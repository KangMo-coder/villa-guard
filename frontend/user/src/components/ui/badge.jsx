import { cn } from '../../lib/cn.js';

const variants = {
  default: 'border-transparent bg-primary text-primary-foreground',
  secondary: 'border-transparent bg-secondary text-secondary-foreground',
  outline: 'border-border bg-card text-foreground',
  destructive: 'border-transparent bg-destructive text-primary-foreground',
};

export const Badge = ({ className, variant = 'default', ...props }) => (
  <span
    data-slot="badge"
    className={cn(
      'inline-flex items-center rounded-md border border-solid px-2 py-0.5 text-xs font-semibold leading-5 transition-colors',
      variants[variant] ?? variants.default,
      className,
    )}
    {...props}
  />
);
