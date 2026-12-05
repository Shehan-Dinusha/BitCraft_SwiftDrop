/** The proof-of-delivery endpoint takes JPEG or PNG up to 5 MB. */
export const MAX_PHOTO_BYTES = 5 * 1024 * 1024;
const ACCEPTED_TYPES = new Set(['image/jpeg', 'image/jpg', 'image/png']);
/** Longest side of a re-encoded photo: plenty to read a label, small enough to stay well under 5 MB. */
const MAX_EDGE_PX = 2560;
const JPEG_QUALITY = 0.85;

/**
 * Returns a photo the backend accepts. A JPEG or PNG under 5 MB is sent as is. Any other image the
 * browser can decode (WebP, AVIF, GIF, BMP, HEIC where supported) or a photo over 5 MB is redrawn and
 * saved as a JPEG, so a courier never has to know which formats are allowed.
 *
 * @throws Error if the browser cannot decode the image or the result is still over 5 MB
 */
export async function toUploadablePhoto(file: File): Promise<File> {
  if (ACCEPTED_TYPES.has(file.type.toLowerCase()) && file.size <= MAX_PHOTO_BYTES) {
    return file;
  }

  let bitmap: ImageBitmap;
  try {
    bitmap = await createImageBitmap(file);
  } catch {
    throw new Error('This photo format is not supported. Take the photo again or choose a JPEG or PNG.');
  }

  const scale = Math.min(1, MAX_EDGE_PX / Math.max(bitmap.width, bitmap.height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.round(bitmap.width * scale);
  canvas.height = Math.round(bitmap.height * scale);
  const ctx = canvas.getContext('2d');
  if (!ctx) {
    bitmap.close();
    throw new Error('The photo could not be prepared. Try again.');
  }
  // JPEG has no transparency: paint white first so transparent areas don't turn black.
  ctx.fillStyle = '#ffffff';
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  bitmap.close();

  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', JPEG_QUALITY));
  if (!blob) {
    throw new Error('The photo could not be prepared. Try again.');
  }
  if (blob.size > MAX_PHOTO_BYTES) {
    throw new Error('The photo is too large even after shrinking it. Take the photo again.');
  }

  const baseName = file.name.replace(/\.[^.]*$/, '') || 'proof-of-delivery';
  return new File([blob], `${baseName}.jpg`, { type: 'image/jpeg', lastModified: Date.now() });
}
