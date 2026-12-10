import { Link } from 'react-router-dom';
import { EmptyState } from '../components/Feedback';

export default function NotFoundPage() {
  return (
    <div className="container-xl py-5">
      <EmptyState icon="bi-signpost-split" title="Page not found"
        action={<Link to="/" className="btn btn-brand">Go to home</Link>}>
        The page you're looking for doesn't exist or has moved.
      </EmptyState>
    </div>
  );
}
