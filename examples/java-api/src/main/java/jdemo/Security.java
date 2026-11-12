package jdemo;

import io.kest.core.Injectable;
import io.kest.http.BlockingExceptionFilter;
import io.kest.http.BlockingGuard;
import io.kest.http.BlockingInterceptor;
import io.kest.http.BlockingCall;
import io.kest.http.ExecutionContext;
import io.kest.http.ForbiddenException;
import io.kest.http.HttpResponse;
import io.kest.http.UnauthorizedException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.List;
import java.util.Map;

/** A custom decorator written in Java: readable by guards through ExecutionContext, no attached behaviour of its own. */
@io.kest.http.Metadata
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
@interface Public { }

/** A custom decorator that brings its own guard. */
@io.kest.http.Guarded(guard = QuotaGuard.class)
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
@interface Quota {
    int perCaller() default 3;
}

/** Global guard in Java: `X-Api-Key: secret` unless the handler is @Public. */
@Injectable
class ApiKeyGuard extends BlockingGuard {
    @Override
    public boolean check(ExecutionContext ctx) {
        if (ctx.annotation(Public.class) != null) return true;
        String key = ctx.getRequest().header("x-api-key");
        if (key == null) throw new UnauthorizedException("Missing X-Api-Key");
        if (!key.equals("secret")) throw new ForbiddenException("Wrong API key");
        return true;
    }
}

@Injectable
class QuotaGuard extends BlockingGuard {
    private final java.util.concurrent.ConcurrentHashMap<String, Integer> used = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public boolean check(ExecutionContext ctx) {
        Quota quota = ctx.annotation(Quota.class);
        if (quota == null) return true;
        int n = used.merge(ctx.getHandler(), 1, Integer::sum);
        if (n > quota.perCaller()) throw new io.kest.http.TooManyRequestsException("Quota of " + quota.perCaller() + " exceeded");
        return true;
    }
}

/** Interceptor in Java: stamps a header on the response. */
@Injectable
class StampInterceptor extends BlockingInterceptor {
    @Override
    public Object around(ExecutionContext ctx, BlockingCall next) {
        ctx.getHttp().setHeader("x-handled-by", ctx.getHandler());
        return next.proceed();
    }
}

/** Exception filter in Java. */
@Injectable
class DuplicateFilter extends BlockingExceptionFilter {
    @Override
    public List<Class<? extends Throwable>> getExceptionTypes() {
        return List.of(io.kest.orm.DuplicateKeyException.class);
    }

    @Override
    public HttpResponse handle(Throwable exception, ExecutionContext ctx) {
        return new HttpResponse(409, Map.of("content-type", "application/json"),
                "{\"statusCode\":409,\"message\":\"already exists\",\"error\":\"Conflict\"}".getBytes(), List.of(), null);
    }
}
