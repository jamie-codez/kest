package jdemo;

import io.kest.apidocs.Docs;
import io.kest.core.Container;
import io.kest.core.DynamicModule;
import io.kest.core.Kest;
import io.kest.http.KestHttp;
import io.kest.http.RunningServer;
import io.kest.http.netty.NettyHttpAdapter;
import io.kest.orm.OrmModule;
import io.kest.orm.postgres.Postgres;

public class Application {

    static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null ? fallback : v;
    }

    /** Databases are configured at startup, the Java way of NestJS' OrmModule.forRoot(...). */
    static DynamicModule orm() {
        return OrmModule.forRoot(b -> {
            b.setSynchronize(true);
            Postgres.postgres(b, "main", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"),
                    env("PG_USER", "kest"), env("PG_PASSWORD", "kest"), 10);
        });
    }

    public static void main(String[] args) throws InterruptedException {
        Container app = Kest.run(AppModule.class, o -> o.importModules(orm()));
        RunningServer server = KestHttp.start(app, new NettyHttpAdapter(Integer.parseInt(env("PORT", "8080"))), http -> {
            http.useGuards(ApiKeyGuard.class);
            http.usePipes(io.kest.validation.ValidationPipe.class);
            Docs.use(http, d -> {
                d.setTitle("Java Library API");
                d.setDescription("A backend written in Java on Kest");
            });
        });
        Thread.currentThread().join();
    }
}
