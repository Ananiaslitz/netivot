package com.sec.sdk.java;

public class KtorSecException extends RuntimeException {
    private final int statusCode;
    private final String responseBody;

    public KtorSecException(int statusCode, String responseBody) {
        super("ktor-sec HTTP " + statusCode + ": " + responseBody);
        this.statusCode = statusCode;
        this.responseBody = responseBody;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getResponseBody() {
        return responseBody;
    }
}
