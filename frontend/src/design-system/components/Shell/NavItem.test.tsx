import { render, screen } from '@testing-library/react';
import { MemoryRouter, Link } from 'react-router-dom';
import { describe, expect, it } from 'vitest';
import { NavItem } from './NavItem';

describe('NavItem', () => {
  it('is a link when usable', () => {
    render(
      <MemoryRouter>
        <NavItem as={Link} to="/merchant/webhooks" icon="webhook" label="Webhooks" />
      </MemoryRouter>
    );
    expect(screen.getByRole('link', { name: 'Webhooks' })).toHaveAttribute('href', '/merchant/webhooks');
  });

  it('is greyed out with its reason, and never a followable link, while disabled', () => {
    render(
      <MemoryRouter>
        <NavItem
          as={Link}
          to="/merchant/webhooks"
          icon="webhook"
          label="Webhooks"
          active
          disabledReason="Available after your business is approved"
        />
      </MemoryRouter>
    );
    const item = screen.getByRole('link', { name: /Webhooks/ });
    expect(item).toHaveAttribute('aria-disabled', 'true');
    expect(item).not.toHaveAttribute('href');
    expect(item).not.toHaveAttribute('aria-current');
    expect(item).toHaveAttribute('title', 'Available after your business is approved');
    expect(item).toHaveTextContent('Available after your business is approved');
  });
});
