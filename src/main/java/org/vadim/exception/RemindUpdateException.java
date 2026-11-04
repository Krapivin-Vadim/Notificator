package org.vadim.exception;

import org.springframework.http.HttpStatus;

public class RemindUpdateException extends NotificationServiceException {
    private static final String MSG = "Unable to update notification time for remind %s";
    public RemindUpdateException(Long remindId) {
        super(MSG.formatted(remindId), HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
