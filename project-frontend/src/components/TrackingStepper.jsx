import { MILESTONES, STATUS_META, formatDateTime } from '../utils/format';

/** Visual milestone tracker: completed steps are filled, the current step pulses. */
export default function TrackingStepper({ status, history = [], compact = false }) {
  const currentIndex = MILESTONES.indexOf(status);
  const reachedAt = Object.fromEntries(history.map((h) => [h.status, h.changedAt]));
  const progress = currentIndex <= 0 ? 0 : (currentIndex / (MILESTONES.length - 1)) * 100;

  return (
    <div className={`tracking-stepper ${compact ? 'compact' : ''}`} style={{ '--progress': `${progress}%` }}>
      <div className="stepper-track" aria-hidden="true"><div className="stepper-fill" /></div>
      <ol className="stepper-steps">
        {MILESTONES.map((step, i) => {
          const state = i < currentIndex ? 'done' : i === currentIndex ? (step === 'DELIVERED' ? 'done' : 'current') : 'todo';
          const meta = STATUS_META[step];
          return (
            <li key={step} className={`stepper-step is-${state}`} aria-current={state === 'current' ? 'step' : undefined}>
              <span className="stepper-dot">
                <i className={`bi ${state === 'done' ? 'bi-check-lg' : meta.icon}`} aria-hidden="true" />
              </span>
              <span className="stepper-label">{meta.label}</span>
              {!compact && <span className="stepper-time">{reachedAt[step] ? formatDateTime(reachedAt[step]) : 'Pending'}</span>}
            </li>
          );
        })}
      </ol>
    </div>
  );
}
