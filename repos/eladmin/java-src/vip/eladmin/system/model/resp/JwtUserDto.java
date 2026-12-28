package vip.eladmin.system.model.resp;

/**
 * Hunt stub, not upstream code: the parameter type of TokenProvider.createToken, which the tests never call.
 * The upstream class (eladmin-system, a Lombok DTO around the JPA entity User) would pull in the JPA model.
 */
public class JwtUserDto {
    public UserId getUser() { throw new UnsupportedOperationException("stub"); }
    public String getUsername() { throw new UnsupportedOperationException("stub"); }

    public static final class UserId {
        public Long getId() { throw new UnsupportedOperationException("stub"); }
    }
}
