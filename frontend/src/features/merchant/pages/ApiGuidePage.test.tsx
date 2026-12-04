import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { ApiGuidePage } from './ApiGuidePage';

function openWebhooksTab() {
  render(
    <MemoryRouter>
      <ApiGuidePage />
    </MemoryRouter>
  );
  fireEvent.click(screen.getByRole('tab', { name: 'Receive updates' }));
  return screen.getByRole('tabpanel', { name: 'Receive updates' });
}

describe('ApiGuidePage, Receive updates', () => {
  it('explains that parcel.status.changed alone includes CREATED and that both events mean two messages', () => {
    const panel = openWebhooksTab();

    expect(within(panel).getByText('Which events to choose.')).toBeInTheDocument();
    expect(panel).toHaveTextContent('with it alone you hear about every new order and every change after that');
    expect(panel).toHaveTextContent('every new order sends you two messages');
    expect(panel).toHaveTextContent('you do not need to choose it to get your status events');
  });

  it('puts Send a test right after the signature check, with the real test message', () => {
    const panel = openWebhooksTab();

    const headings = within(panel)
      .getAllByRole('heading')
      .map((heading) => heading.textContent);
    const check = headings.indexOf('Check that it is from us');
    expect(check).toBeGreaterThanOrEqual(0);
    expect(headings[check + 1]).toBe('Send a test');

    const example = within(panel).getByText(/X-SwiftDrop-Event: webhook\.test\.ping/);
    expect(example).toHaveTextContent('"type":"webhook.test.ping","apiVersion":1');
    expect(example).toHaveTextContent('"data":{"message":"Test message from SwiftDrop"}');
    expect(example).toHaveTextContent('X-SwiftDrop-Attempt: 1');
    expect(panel).toHaveTextContent('Your API key cannot send a test.');
    expect(panel).toHaveTextContent('answers 200 even when your address answered with an error');
  });
});
