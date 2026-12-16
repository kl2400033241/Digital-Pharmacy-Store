/**
 * Shrinks a photo in the browser before it is uploaded, so phone pictures (often 4000+ px and
 * several MB) reach the prescription scanner quickly. The longest side is limited to maxSide
 * pixels with the aspect ratio kept, which is still plenty for printed and handwritten text.
 * Small images are returned untouched, as is any image the browser cannot decode.
 */
export const MAX_SIDE = 1600;
const RESIZE_ABOVE_BYTES = 1.5 * 1024 * 1024;
const JPEG_QUALITY = 0.88;

async function decode(file) {
  if (typeof createImageBitmap === 'function') {
    try {
      // Applies the photo's EXIF rotation, so sideways phone shots are uploaded upright.
      return await createImageBitmap(file, { imageOrientation: 'from-image' });
    } catch {
      /* fall back to an <img> element below */
    }
  }
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    img.decoding = 'async';
    img.src = url;
    await img.decode();
    return img;
  } finally {
    URL.revokeObjectURL(url);
  }
}

function toBlob(canvas, type, quality) {
  return new Promise((resolve) => canvas.toBlob(resolve, type, quality));
}

/**
 * Returns { file, resized, width, height, originalWidth, originalHeight }.
 * file is the original File when no resize was needed or the result would not be smaller.
 */
export async function resizeForUpload(file, { maxSide = MAX_SIDE } = {}) {
  let source;
  try {
    source = await decode(file);
  } catch {
    return { file, resized: false };
  }
  const originalWidth = source.width;
  const originalHeight = source.height;
  const longest = Math.max(originalWidth, originalHeight);
  if (longest <= maxSide && file.size <= RESIZE_ABOVE_BYTES) {
    source.close?.();
    return { file, resized: false, width: originalWidth, height: originalHeight, originalWidth, originalHeight };
  }

  const scale = Math.min(1, maxSide / longest);
  const width = Math.max(1, Math.round(originalWidth * scale));
  const height = Math.max(1, Math.round(originalHeight * scale));
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d');
  ctx.fillStyle = '#ffffff';                 // transparent PNG areas become white, not black, in JPEG
  ctx.fillRect(0, 0, width, height);
  ctx.imageSmoothingEnabled = true;
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(source, 0, 0, width, height);
  source.close?.();

  const blob = await toBlob(canvas, 'image/jpeg', JPEG_QUALITY);
  if (!blob || blob.size >= file.size) {
    return { file, resized: false, width: originalWidth, height: originalHeight, originalWidth, originalHeight };
  }
  const name = `${(file.name || 'prescription').replace(/\.[^.]+$/, '')}.jpg`;
  const resizedFile = new File([blob], name, { type: 'image/jpeg', lastModified: Date.now() });
  return { file: resizedFile, resized: true, width, height, originalWidth, originalHeight };
}
