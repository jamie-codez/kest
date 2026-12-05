/** The same small application in each language Kest supports; the landing page shows them side by side. Every one mirrors code that is built and tested in the repository. */
export const HERO_SAMPLES = [
  { id: "kotlin", label: "Kotlin", lang: "kotlin", code: `@Injectable
class UserService(@Value("app.name") private val app: String) {
    fun find(id: String): UserDto? = repo.find(id)
}

@Controller("/users")
class UserController(private val users: UserService) {

    @Post
    fun create(@Body body: CreateUserDto): UserDto = users.register(body)

    @Get("/{id}")
    fun get(@PathParam id: String): UserDto =
        users.find(id) ?: throw NotFoundException("user $id not found")
}

@Module(providers = [UserService::class], controllers = [UserController::class])
class UsersModule` },
  { id: "java", label: "Java", lang: "java", code: `@Injectable
public class UserService {
    public UserService(@Value("app.name") String app) { /* ... */ }
    public UserDto find(String id) { return repo.find(id); }
}

@Controller("/users")
public class UserController {
    private final UserService users;
    public UserController(UserService users) { this.users = users; }

    @Post("")
    public UserDto create(@Body CreateUserDto body) { return users.register(body); }

    @Get("/{id}")
    public UserDto get(@PathParam("id") String id) {
        var user = users.find(id);
        if (user == null) throw new NotFoundException("user " + id + " not found");
        return user;
    }
}

@Module(providers = UserService.class, controllers = UserController.class)
public class UsersModule {}` },
  { id: "groovy", label: "Groovy", lang: "groovy", code: `@Injectable
class UserService {
    UserService(@Value("app.name") String app) { /* ... */ }
    UserDto find(String id) { repo.find(id) }
}

@Controller("/users")
class UserController {
    private final UserService users
    UserController(UserService users) { this.users = users }

    @Post("") @HttpCode(201)
    UserDto create(@Validated @Body CreateUserDto body) { users.register(body) }

    @Get("/{id}")
    UserDto get(@PathParam("id") String id) {
        users.find(id) ?: { throw new NotFoundException("user $id not found") }()
    }
}

@Module(providers = [UserService], controllers = [UserController])
class UsersModule {}` },
  { id: "scala", label: "Scala", lang: "scala", code: `@Injectable
class UserService(@Value("app.name") app: String) {
  def find(id: String): UserDto = repo.find(id)
}

@Controller("/users")
class UserController(users: UserService) {

  @Post("") @HttpCode(201)
  def create(@Validated(groups = Array[Class[_]]()) @Body body: CreateUserDto): UserDto =
    users.register(body)

  @Get("/{id}")
  def get(@PathParam("id") id: String): UserDto =
    Option(users.find(id)).getOrElse(throw new NotFoundException(s"user $id not found"))
}

@Module(providers = Array(classOf[UserService]), controllers = Array(classOf[UserController]))
class UsersModule` },
  { id: "clojure", label: "Clojure", lang: "clojure", code: `(ns users.app
  (:require [kest.core :as kest]))

(definterface UsersModule)
(deftype UserService [])
(deftype UserController [^UserService users])

(def module
  (kest/module UsersModule
    {:providers   [{:type UserService :factory (fn [_] (UserService.))}]
     :controllers [{:type UserController :path "/users"
                    :factory (fn [r] (UserController. (kest/get r UserService)))
                    :routes  [{:method :get :path "/{id}"
                               :handler (fn [self ctx] {:id (kest/path ctx "id")})}
                              {:method :post :path "" :status 201
                               :handler (fn [self ctx] (kest/body-as ctx java.util.Map))}]}]}))` },
] as const;
