package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.IngestJsonErrors;
import com.misfinanzas.expensetracker.security.IngestPayloadTooLargeException;
import com.misfinanzas.expensetracker.service.AmountRejectedException;
import com.misfinanzas.expensetracker.service.IngestTokenRevokedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;

/**
 * Answers every failure under {@code /api/ingest} with a JSON body {@code {"error", "message"}} (spec R18), never
 * with an HTML page. It is a resolver and not a controller advice because a 404 or a 405 happens before any
 * controller is chosen, so an advice scoped to the ingest controller would never see them. Outside that path it
 * returns null, leaving the exception to the rest of the application. Nothing is forwarded to {@code /error} and no
 * stack trace or exception message reaches the body.
 *
 * <p>Register it once, as a bean: it must be the first resolver to see an exception.
 */
public class IngestErrorResolver implements HandlerExceptionResolver, Ordered {

    static final String BASE = "/api/ingest";

    private static final Logger log = LoggerFactory.getLogger(IngestErrorResolver.class);

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
                                         Exception exception) {
        if (!isIngestPath(request)) {
            return null;
        }
        try {
            if (hasCause(exception, IngestPayloadTooLargeException.class)) {
                write(response, 413, IngestJsonErrors.PAYLOAD_TOO_LARGE, "Request body is too large");
            } else if (exception instanceof NoResourceFoundException || exception instanceof NoHandlerFoundException) {
                write(response, 404, "not_found", "No such endpoint");
            } else if (exception instanceof HttpRequestMethodNotSupportedException) {
                write(response, 405, "method_not_allowed", "Method not allowed");
            } else if (exception instanceof HttpMediaTypeNotSupportedException) {
                write(response, 415, "unsupported_media_type", "Content-Type must be application/json");
            } else if (exception instanceof MalformedIngestRequestException malformed) {
                write(response, 400, malformed.getCode(), malformed.getMessage());
            } else if (exception instanceof HttpMessageNotReadableException) {
                write(response, 400, MalformedIngestRequestException.MALFORMED_REQUEST, "A request body is required");
            } else if (exception instanceof AmountRejectedException rejected) {
                write(response, 422, rejected.getCode(), rejected.getMessage());
            } else if (exception instanceof IngestTokenRevokedException) {
                write(response, 401, IngestJsonErrors.UNAUTHORIZED, "Missing or invalid token");
            } else {
                log.error("Ingest request failed", exception);
                write(response, 500, IngestJsonErrors.INTERNAL_ERROR, "Unexpected error");
            }
        } catch (IOException e) {
            log.warn("Could not write the ingest error response: {}", e.getClass().getSimpleName());
        }
        return new ModelAndView(); // handled: the response is complete
    }

    private static boolean isIngestPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String path = uri.substring(Math.min(request.getContextPath().length(), uri.length()));
        return path.equals(BASE) || path.startsWith(BASE + "/");
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }

    private static void write(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.resetBuffer();
        IngestJsonErrors.write(response, status, code, message);
    }
}
