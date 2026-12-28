// lenve/vhr @ 28a9f8a — the login path of vhr-web with its one-session-per-user limit, built at the class level.
// The class under test is vhr's own LoginFilter (java-src/, compiled unmodified), wired like
// SecurityConfig.loginFilter() (SecurityConfig.java:93-102) to Spring Security 7.1.2's
// ConcurrentSessionControlAuthenticationStrategy (maximum 1 session) and SessionRegistryImpl.
// The package gives access to LoginFilter's package-private @Autowired field `sessionRegistry` (LoginFilter.java:44).
package org.javaboy.vhr.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.javaboy.vhr.model.Hr
import org.javaboy.vhr.model.Role
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockServletContext
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolderStrategy
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.core.session.SessionRegistryImpl
import org.springframework.security.web.authentication.session.ConcurrentSessionControlAuthenticationStrategy
import org.springframework.security.web.context.HttpRequestResponseHolder
import org.springframework.security.web.context.SecurityContextRepository
import java.util.ArrayList
import java.util.Collections

/**
 * Classes run as ignored sections in every login test. The spring-test mocks stand for Tomcat's request, response
 * and session objects, which belong to one request (or one browser) and are never shared between the threads of a
 * scenario. `java.util.Locale`: under `sc`/`jmm`, the read of `Locale.defaultLocale` returns the String "" instead of
 * the Locale (ToolGapLocaleDefaultTest), and the mocks, `String.toLowerCase()` and others call `Locale.getDefault()`.
 */
fun ignoredInLoginTests(className: String): Boolean =
    className == "java.util.Locale" || className.startsWith("org.springframework.mock.")

/** The vhr user of every login: `HrService.loadUserByUsername` reads a fresh `Hr` from the database each time. */
fun hr(username: String): Hr {
    val hr = Hr()
    hr.setUsername(username)
    hr.setEnabled(true)
    hr.setRoles(ArrayList<Role>())
    return hr
}

/**
 * Stands for the `DaoAuthenticationProvider` over `HrService` that Spring Boot builds for vhr: a correct password
 * yields an authenticated token whose principal is a fresh [hr] (HrService.java:34-41).
 */
class FakeAuthenticationManager : AuthenticationManager {
    override fun authenticate(authentication: Authentication): Authentication {
        // The principal of the login request is the user name (UsernamePasswordAuthenticationFilter.java:79-84).
        // Not `authentication.name`: this Lincheck build fakes every java.security.Principal method as a file
        // operation and throws (ToolGapPrincipalGetNameTest).
        val user = hr(authentication.principal as String)
        return UsernamePasswordAuthenticationToken.authenticated(user, null, user.authorities)
    }
}

/**
 * Replaces the static, thread-local `SecurityContextHolder` strategy: every login request starts with an empty
 * context (a login request in production), and the context the filter sets is not read by any other operation.
 */
class PerRequestContextStrategy : SecurityContextHolderStrategy {
    override fun clearContext() {}
    override fun getContext(): SecurityContext = SecurityContextImpl()
    override fun setContext(context: SecurityContext) {}
    override fun createEmptyContext(): SecurityContext = SecurityContextImpl()
}

/**
 * Replaces vhr's `DelegatingSecurityContextRepository` (SecurityConfig.java:97-99), which stores the new context in
 * the request and session of the login itself; no other operation reads it.
 */
class NoOpContextRepository : SecurityContextRepository {
    override fun loadContext(requestResponseHolder: HttpRequestResponseHolder): SecurityContext = SecurityContextImpl()
    override fun saveContext(context: SecurityContext, request: HttpServletRequest, response: HttpServletResponse) {}
    override fun containsContext(request: HttpServletRequest): Boolean = false
}

/**
 * The beans that take part in a login of vhr-web: the session registry (SecurityConfig.java:50-53), the login filter
 * with its session strategy (SecurityConfig.java:60-104), and `LoginFilter`'s registration of the new session.
 */
class VhrLogin {
    private val servletContext = MockServletContext()
    private val registry = SessionRegistryImpl()
    private val filter = LoginFilter()

    init {
        filter.setAuthenticationManager(FakeAuthenticationManager())
        filter.setFilterProcessesUrl("/doLogin")
        filter.setSecurityContextRepository(NoOpContextRepository())
        filter.setSecurityContextHolderStrategy(PerRequestContextStrategy())
        val sessionStrategy = ConcurrentSessionControlAuthenticationStrategy(registry)
        sessionStrategy.setMaximumSessions(1)
        filter.setSessionAuthenticationStrategy(sessionStrategy)
        // vhr's handlers (SecurityConfig.java:63-92) only write a JSON body; these mark the outcome in the status.
        filter.setAuthenticationSuccessHandler { _, response, _ -> response.setStatus(200) }
        filter.setAuthenticationFailureHandler { _, response, _ -> response.setStatus(401) }
        // Spring's @Autowired field injection (LoginFilter.java:43-44).
        filter.sessionRegistry = registry
    }

    /**
     * `POST /doLogin` of user "admin" with the right password and verification code, from the browser session
     * [sessionId]. Returns "ok" or "failed" (the failure handler ran).
     */
    fun login(sessionId: String): String {
        val session = MockHttpSession(servletContext, sessionId)
        session.setAttribute("verify_code", "abcd")
        val request = MockHttpServletRequest(servletContext, "POST", "/doLogin")
        request.setSession(session)
        request.addParameter("username", "admin")
        request.addParameter("password", "123")
        request.addParameter("code", "ABCD")
        val response = MockHttpServletResponse()
        filter.doFilter(request, response, FilterChain { _, _ -> })
        return if (response.status == 200) "ok" else "failed"
    }

    /**
     * The sessions of "admin" that `ConcurrentSessionFilter` lets through: registered and not expired
     * (an expired one gets "您已在另一台设备登录，本次登录已下线!", SecurityConfig.java:149-157).
     * Sorted session ids joined by commas.
     */
    fun activeSessions(): String {
        val sessions = registry.getAllSessions(hr("admin"), false)
        val ids = ArrayList<String>()
        for (i in 0 until sessions.size) ids.add(sessions.get(i).sessionId)
        Collections.sort(ids)
        val sb = StringBuilder()
        for (i in 0 until ids.size) {
            if (i > 0) sb.append(',')
            sb.append(ids.get(i))
        }
        return sb.toString()
    }
}
