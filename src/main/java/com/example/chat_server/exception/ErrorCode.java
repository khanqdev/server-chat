package com.example.chat_server.exception;

// Machine-readable error codes of the API contract; the client translates them, the server never sends UI text
public final class ErrorCode {
    public static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    public static final String OTP_INVALID = "OTP_INVALID";
    public static final String OTP_EXPIRED = "OTP_EXPIRED";
    public static final String OTP_LOCKED = "OTP_LOCKED";
    public static final String TOKEN_REUSED = "TOKEN_REUSED";
    public static final String TOKEN_EXPIRED = "TOKEN_EXPIRED";
    public static final String UNAUTHORIZED = "UNAUTHORIZED";
    public static final String AUTH_INVALID_CREDENTIALS = "AUTH_INVALID_CREDENTIALS";
    public static final String AUTH_LOCKED = "AUTH_LOCKED";
    public static final String GOOGLE_TOKEN_INVALID = "GOOGLE_TOKEN_INVALID";
    public static final String ACCOUNT_LINK_REQUIRED = "ACCOUNT_LINK_REQUIRED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String NOT_MEMBER = "NOT_MEMBER";
    public static final String MESSAGING_RESTRICTED = "MESSAGING_RESTRICTED";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String EMAIL_TAKEN = "EMAIL_TAKEN";
    public static final String RATE_LIMITED = "RATE_LIMITED";
    public static final String ALREADY_FRIENDS = "ALREADY_FRIENDS";
    public static final String REQUEST_EXISTS = "REQUEST_EXISTS";
    public static final String FRIEND_REQUEST_LIMIT = "FRIEND_REQUEST_LIMIT";
    public static final String USER_BLOCKED = "USER_BLOCKED";
    public static final String UPLOAD_NOT_FOUND = "UPLOAD_NOT_FOUND";
    public static final String GROUP_TOO_SMALL = "GROUP_TOO_SMALL";
    public static final String GROUP_FULL = "GROUP_FULL";
    public static final String NOT_FRIENDS = "NOT_FRIENDS";
    public static final String NOT_SENDER = "NOT_SENDER";
    public static final String RECALL_WINDOW_EXPIRED = "RECALL_WINDOW_EXPIRED";
    public static final String OWNER_MUST_TRANSFER = "OWNER_MUST_TRANSFER";
    public static final String CONVERSATION_DISSOLVED = "CONVERSATION_DISSOLVED";
    public static final String FILE_TOO_LARGE = "FILE_TOO_LARGE";
    public static final String FILE_TYPE_BLOCKED = "FILE_TYPE_BLOCKED";
    public static final String FILE_MISMATCH = "FILE_MISMATCH";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    private ErrorCode() {}
}
