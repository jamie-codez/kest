package jdemo;

import io.kest.core.Module;
import io.kest.json.jackson.JacksonJsonModule;
import io.kest.orm.OrmModule;
import io.kest.validation.ValidationModule;

@Module(
        imports = {OrmModule.class, JacksonJsonModule.class, ValidationModule.class},
        providers = {
                Repositories.BookRepository.class, Repositories.ReaderRepository.class, Repositories.ClubRepository.class, Repositories.MemberRepository.class,
                ApiKeyGuard.class, QuotaGuard.class, StampInterceptor.class, DuplicateFilter.class
        },
        controllers = {BookController.class})
public class AppModule {
}
