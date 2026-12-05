import { useEffect, useState, useRef } from 'react';
import { Modal } from '@/design-system/primitives/Modal';
import { Button } from '@/design-system/primitives/Button';
import { Input } from '@/design-system/primitives/Input';
import { Field } from '@/design-system/primitives/Field';
import { StatusBanner } from '@/design-system/components/StatusBanner/StatusBanner';
import { deliveryApi } from '@/services/api/deliveryApi';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import { toUploadablePhoto } from '@/features/courier/utils/toUploadablePhoto';
import { Camera, PenTool, CheckCircle2, X } from 'lucide-react';

export interface ProofOfDeliveryCaptureModalProps {
  open: boolean;
  onClose: () => void;
  deliveryId: string;
  onVerified: () => void;
  /** Saves the step the photo proves: delivered, or returned to the sender. */
  onComplete: () => Promise<void>;
  /** Bringing it back to the sender instead of delivering it. */
  returning?: boolean;
}

export function ProofOfDeliveryCaptureModal({
  open,
  onClose,
  deliveryId,
  onVerified,
  onComplete,
  returning = false
}: ProofOfDeliveryCaptureModalProps) {
  const [recipientName, setRecipientName] = useState('');
  const [recipientSignature, setRecipientSignature] = useState('');
  const [photoFile, setPhotoFile] = useState<File | null>(null);
  const [loading, setLoading] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [successMsg, setSuccessMsg] = useState<string | null>(null);

  const fileInputRef = useRef<HTMLInputElement>(null);
  const previewCanvasRef = useRef<HTMLCanvasElement>(null);

  // Draw the preview onto a canvas from the decoded file instead of handing a URL derived
  // from user input to <img src>, so no DOM-sourced string ever reaches a URL/HTML sink.
  useEffect(() => {
    if (!photoFile) return;
    let cancelled = false;
    createImageBitmap(photoFile)
      .then((bitmap) => {
        const canvas = previewCanvasRef.current;
        if (cancelled || !canvas) {
          bitmap.close();
          return;
        }
        const scale = Math.min(1, 640 / bitmap.width);
        canvas.width = Math.round(bitmap.width * scale);
        canvas.height = Math.round(bitmap.height * scale);
        canvas.getContext('2d')?.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
        bitmap.close();
      })
      .catch(() => {
        if (!cancelled) setErrorMsg('Could not read the selected photo. Please choose another image.');
      });
    return () => {
      cancelled = true;
    };
  }, [photoFile]);

  const handleFileChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;

    // Any image is fine here: toUploadablePhoto turns other formats and large photos into a JPEG on submit.
    if (!file.type.startsWith('image/')) {
      setErrorMsg('Choose an image file.');
      return;
    }

    setErrorMsg(null);
    setPhotoFile(file);
  };

  const handleClearPhoto = () => {
    setPhotoFile(null);
    if (fileInputRef.current) {
      fileInputRef.current.value = '';
    }
  };

  const handleSubmitPhotoAndComplete = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!recipientName.trim()) {
      setErrorMsg('Recipient name is required.');
      return;
    }

    if (!photoFile) {
      setErrorMsg('Take or choose a photo of the parcel.');
      return;
    }

    try {
      setLoading(true);
      setErrorMsg(null);

      // 1. Upload photo + recipient name; the backend marks the proof verified on success.
      //    The backend takes only JPEG/PNG up to 5 MB, so other formats are re-encoded first.
      const uploadable = await toUploadablePhoto(photoFile);
      await deliveryApi.uploadProofOfDeliveryMultipart(
        deliveryId,
        uploadable,
        recipientName.trim(),
        recipientSignature.trim() || undefined
      );

      setSuccessMsg('Photo saved.');
      onVerified();

      // 2. The step itself
      await onComplete();

      setTimeout(() => {
        onClose();
        handleClearPhoto();
        setRecipientName('');
        setRecipientSignature('');
      }, 1000);
    } catch (err: unknown) {
      setErrorMsg(apiErrorMessage(err, 'The photo could not be uploaded. Try again.'));
    } finally {
      setLoading(false);
    }
  };

  return (
    <Modal
      open={open}
      onClose={onClose}
      title={returning ? 'Proof of return' : 'Proof of delivery'}
      description="Photo of the parcel and who received it."
      size="md"
    >
      <div className="space-y-4 pt-2" data-density="touch">
        {errorMsg && (
          <StatusBanner tone="danger" title="Not saved" onDismiss={() => setErrorMsg(null)}>
            {errorMsg}
          </StatusBanner>
        )}
        {successMsg && (
          <StatusBanner tone="success" title="Success" onDismiss={() => setSuccessMsg(null)}>
            <div className="flex items-center gap-2">
              <CheckCircle2 className="h-5 w-5 text-status-success-fg" />
              <span>{successMsg}</span>
            </div>
          </StatusBanner>
        )}

        <form onSubmit={handleSubmitPhotoAndComplete} className="space-y-4 py-1">
          <Field label={returning ? 'Handed back to' : 'Received by'} required>
            <Input
              value={recipientName}
              onChange={(e) => setRecipientName(e.target.value)}
              className="min-h-[48px]"
              required
              autoFocus
            />
          </Field>

          <Field label="Photo" required>
            <div className="space-y-2">
              <input
                ref={fileInputRef}
                id="pod-photo-file-input"
                type="file"
                accept="image/*"
                capture="environment"
                className="hidden"
                onChange={handleFileChange}
              />

              {!photoFile ? (
                <label
                  htmlFor="pod-photo-file-input"
                  className="flex min-h-[96px] cursor-pointer flex-col items-center justify-center gap-2 rounded-xl border-2 border-dashed border-border-selected bg-brand-subtle p-4 text-center transition-colors hover:bg-brand-subtle active:bg-brand-subtle"
                >
                  <div className="grid h-10 w-10 place-items-center rounded-full bg-brand-subtle text-brand-primary">
                    <Camera className="h-5 w-5" />
                  </div>
                  <div>
                    <span className="text-sm font-bold text-brand-primary">Take photo</span>
                    <p className="text-xs text-secondary">or choose one from the gallery</p>
                  </div>
                </label>
              ) : (
                <div className="relative overflow-hidden rounded-xl border border-border-selected bg-canvas p-2">
                  <canvas
                    ref={previewCanvasRef}
                    role="img"
                    aria-label="Proof of Delivery preview"
                    className="max-h-48 w-full rounded-lg object-contain bg-canvas"
                  />
                  <div className="mt-2 flex items-center justify-between px-1">
                    <span className="truncate text-xs font-medium text-secondary">
                      {photoFile?.name} ({(photoFile ? photoFile.size / 1024 : 0).toFixed(0)} KB)
                    </span>
                    <Button
                      type="button"
                      variant="destructive"
                      density="touch"
                      className="min-h-[36px] text-xs"
                      onClick={handleClearPhoto}
                    >
                      <X className="mr-1 h-3.5 w-3.5" />
                      Retake
                    </Button>
                  </div>
                </div>
              )}
            </div>
          </Field>

          <Field label="Note (optional)">
            <div className="relative">
              <Input
                value={recipientSignature}
                onChange={(e) => setRecipientSignature(e.target.value)}
                className="min-h-[44px] pl-9"
              />
              <PenTool className="absolute left-3 top-3.5 h-4 w-4 text-muted" />
            </div>
          </Field>

          <Button
            type="submit"
            variant="primary"
            className="w-full min-h-[52px] text-base font-bold shadow-md"
            loading={loading}
            disabled={loading || !recipientName.trim() || !photoFile}
          >
            <CheckCircle2 className="mr-2 h-5 w-5" />
            {returning ? 'Complete return' : 'Complete delivery'}
          </Button>
        </form>
      </div>
    </Modal>
  );
}
