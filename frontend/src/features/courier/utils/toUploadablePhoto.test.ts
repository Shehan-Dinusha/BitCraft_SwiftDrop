import { afterEach, describe, expect, it, vi } from 'vitest';
import { MAX_PHOTO_BYTES, toUploadablePhoto } from './toUploadablePhoto';

function fileOf(type: string, size: number, name = 'photo.bin'): File {
  return new File([new Uint8Array(size)], name, { type });
}

function stubDecodeAndEncode(width: number, height: number, encodedBytes: number) {
  const close = vi.fn();
  vi.stubGlobal('createImageBitmap', vi.fn().mockResolvedValue({ width, height, close }));
  const drawImage = vi.fn();
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({
    fillRect: vi.fn(),
    drawImage,
    fillStyle: ''
  } as unknown as CanvasRenderingContext2D);
  const toBlob = vi
    .spyOn(HTMLCanvasElement.prototype, 'toBlob')
    .mockImplementation((cb) => cb(new Blob([new Uint8Array(encodedBytes)], { type: 'image/jpeg' })));
  return { close, drawImage, toBlob };
}

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('toUploadablePhoto', () => {
  it('sends a small JPEG or PNG unchanged', async () => {
    const jpeg = fileOf('image/jpeg', 1000);
    const png = fileOf('image/png', 1000);
    expect(await toUploadablePhoto(jpeg)).toBe(jpeg);
    expect(await toUploadablePhoto(png)).toBe(png);
  });

  it('re-encodes a WebP photo as JPEG with a .jpg name', async () => {
    const { toBlob, close } = stubDecodeAndEncode(800, 600, 2000);
    const result = await toUploadablePhoto(fileOf('image/webp', 3000, 'parcel.webp'));
    expect(result.type).toBe('image/jpeg');
    expect(result.name).toBe('parcel.jpg');
    expect(result.size).toBe(2000);
    expect(toBlob).toHaveBeenCalledWith(expect.any(Function), 'image/jpeg', 0.85);
    expect(close).toHaveBeenCalled();
  });

  it('shrinks a JPEG over 5 MB so its longest side is 2560 px', async () => {
    const { drawImage } = stubDecodeAndEncode(5120, 3840, 1_500_000);
    const result = await toUploadablePhoto(fileOf('image/jpeg', MAX_PHOTO_BYTES + 1, 'big.jpg'));
    expect(result.size).toBe(1_500_000);
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 0, 0, 2560, 1920);
  });

  it('explains when the browser cannot read the image', async () => {
    vi.stubGlobal('createImageBitmap', vi.fn().mockRejectedValue(new Error('decode')));
    await expect(toUploadablePhoto(fileOf('image/heic', 1000))).rejects.toThrow(/not supported/);
  });

  it('refuses a result still over 5 MB', async () => {
    stubDecodeAndEncode(2000, 2000, MAX_PHOTO_BYTES + 1);
    await expect(toUploadablePhoto(fileOf('image/webp', 1000))).rejects.toThrow(/too large/);
  });
});
