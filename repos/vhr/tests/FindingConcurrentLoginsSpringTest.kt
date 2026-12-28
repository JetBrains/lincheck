// Verifier's control for F1 (lenve/vhr): the same two simultaneous logins, with no vhr code at all.
// Spring Security 7.1.2's own UsernamePasswordAuthenticationFilter with the session strategy that
// SessionManagementConfigurer builds for `sessionManagement { maximumSessions(1) }`
// (SessionManagementConfigurer.java:570-583): check (ConcurrentSessionControlAuthenticationStrategy, maximum 1),
// then register (RegisterSessionAuthenticationStrategy), in a CompositeSessionAuthenticationStrategy.
// The session-fixation strategy that Spring puts between the two is left out: it only lengthens the window.
// The principal is Spring's own `User` (equals/hashCode by user name).
package org.javaboy.vhr.config

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import jakarta.servlet.FilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockServletContext
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.session.SessionRegistryImpl
import org.springframework.security.core.userdetails.User
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy
import org.springframework.security.web.authentication.session.ConcurrentSessionControlAuthenticationStrategy
import org.springframework.security.web.authentication.session.RegisterSessionAuthenticationStrategy
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy
import java.util.ArrayList
import java.util.Collections

private fun springUser(name: String): User = User(name, "", ArrayList<GrantedAuthority>())

/** A correct password yields an authenticated token whose principal is a fresh Spring `User`. */
class SpringUserAuthenticationManager : AuthenticationManager {
    override fun authenticate(authentication: Authentication): Authentication {
        // Not `authentication.name`: Lincheck fakes java.security.Principal methods (ToolGapPrincipalGetNameTest).
        val user = springUser(authentication.principal as String)
        return UsernamePasswordAuthenticationToken.authenticated(user, null, user.authorities)
    }
}

class SpringLogin {
    private val servletContext = MockServletContext()
    private val registry = SessionRegistryImpl()
    private val filter = UsernamePasswordAuthenticationFilter()

    init {
        filter.setAuthenticationManager(SpringUserAuthenticationManager())
        filter.setFilterProcessesUrl("/login")
        filter.setSecurityContextRepository(NoOpContextRepository())
        filter.setSecurityContextHolderStrategy(PerRequestContextStrategy())
        val check = ConcurrentSessionControlAuthenticationStrategy(registry)
        check.setMaximumSessions(1)
        val register = RegisterSessionAuthenticationStrategy(registry)
        val strategies = ArrayList<SessionAuthenticationStrategy>()
        strategies.add(check)
        strategies.add(register)
        filter.setSessionAuthenticationStrategy(CompositeSessionAuthenticationStrategy(strategies))
        filter.setAuthenticationSuccessHandler { _, response, _ -> response.setStatus(200) }
        filter.setAuthenticationFailureHandler { _, response, _ -> response.setStatus(401) }
    }

    /** `POST /login` of user "admin" with the right password from the browser session [sessionId]. */
    fun login(sessionId: String): String {
        val session = MockHttpSession(servletContext, sessionId)
        val request = MockHttpServletRequest(servletContext, "POST", "/login")
        request.setSession(session)
        request.addParameter("username", "admin")
        request.addParameter("password", "123")
        val response = MockHttpServletResponse()
        filter.doFilter(request, response, FilterChain { _, _ -> })
        return if (response.status == 200) "ok" else "failed"
    }

    /** Sorted ids of the registered, non-expired sessions of "admin" (what `ConcurrentSessionFilter` lets through). */
    fun activeSessions(): String {
        val sessions = registry.getAllSessions(springUser("admin"), false)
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

class FindingConcurrentLoginsSpringTest {
    private val app = SpringLogin()

    @Operation fun loginS2(): String = app.login("s2")
    @Operation fun loginS3(): String = app.login("s3")
    @Operation fun activeSessions(): String = app.activeSessions()

    // Sequentially the second login expires the first: activeSessions() returns "s2" or "s3".
    private fun options() = LincheckSettings {
        modelChecking { addGuarantee(forClasses { ignoredInLoginTests(it) }.allMethods().ignore()) }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingConcurrentLoginsSpringTest::loginS2) }
                    thread { actor(FindingConcurrentLoginsSpringTest::loginS3) }
                }
                post { actor(FindingConcurrentLoginsSpringTest::activeSessions) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
