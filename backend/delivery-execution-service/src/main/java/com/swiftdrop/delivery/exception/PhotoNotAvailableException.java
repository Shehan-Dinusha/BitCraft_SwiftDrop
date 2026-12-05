package com.swiftdrop.delivery.exception;

/** The delivery has no proof-of-delivery photo that can be shown (none saved, or the file is gone). */
public class PhotoNotAvailableException extends RuntimeException {
    public PhotoNotAvailableException(String message) {
        super(message);
    }
}
