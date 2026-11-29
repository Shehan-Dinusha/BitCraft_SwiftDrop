import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { analyticsAiApi } from '@/services/api/analyticsAiApi';
import { FailureReasons } from './FailureReasons';

const show = (district?: 'GALLE') =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <FailureReasons from="2026-11-23" to="2026-11-29" district={district} />
    </QueryClientProvider>
  );

const period = { from: '2026-11-23', to: '2026-11-29', timezone: 'Asia/Colombo' as const };

describe('FailureReasons', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('lists each cause in words with its count and share, most first', async () => {
    const load = vi.spyOn(analyticsAiApi, 'getFailureReasons').mockResolvedValue({
      ...period,
      failed: 8,
      causes: [
        { cause: 'RECIPIENT_UNAVAILABLE', failed: 6 },
        { cause: 'NOT_RECORDED', failed: 2 }
      ]
    });
    show('GALLE');

    const list = await screen.findByRole('list', { name: 'Failed deliveries by cause' });
    const rows = within(list).getAllByRole('listitem');
    expect(rows[0]).toHaveTextContent('Recipient not available');
    expect(rows[0]).toHaveTextContent('675%');
    expect(rows[1]).toHaveTextContent('No reason given');
    expect(rows[1]).toHaveTextContent('225%');
    expect(screen.queryByText('RECIPIENT_UNAVAILABLE')).not.toBeInTheDocument();
    expect(load).toHaveBeenCalledWith('2026-11-23', '2026-11-29', 'GALLE', expect.anything());
  });

  it('says so when nothing failed', async () => {
    vi.spyOn(analyticsAiApi, 'getFailureReasons').mockResolvedValue({
      ...period,
      failed: 0,
      causes: []
    });
    show();

    expect(await screen.findByText('No failed deliveries in this period')).toBeInTheDocument();
  });
});
