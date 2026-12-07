package dev.fridman.siteaccess.web.error;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

public final class ApiErrors {

    private ApiErrors() {
    }

    public static ProblemDetail of(int status, String title, String detail, String path) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(status), detail);
        problem.setTitle(title);
        problem.setProperty("path", path);
        return problem;
    }

    public static ProblemDetail of(HttpStatus status, String title, String detail, String path) {
        return of(status.value(), title, detail, path);
    }
}
