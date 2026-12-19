import { Component } from 'react';
import ErrorPage from './ErrorPage.jsx';

export default class ErrorBoundary extends Component {
  constructor(props) {
    super(props);
    this.state = { hasError: false, message: '' };
  }

  static getDerivedStateFromError(error) {
    return {
      hasError: true,
      message: error?.message || 'An unexpected error occurred while rendering this page.',
    };
  }

  render() {
    if (this.state.hasError) {
      return (
        <ErrorPage
          code="500"
          title="Something went wrong"
          message={this.state.message}
          actionLabel="Reload app"
          onAction={() => window.location.reload()}
        />
      );
    }
    return this.props.children;
  }
}
