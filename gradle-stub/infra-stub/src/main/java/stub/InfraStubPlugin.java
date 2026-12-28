package stub;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/** No-op stand-in for kotlinx.team.infra, whose repository is unreachable from the sandbox. */
public class InfraStubPlugin implements Plugin<Project> {
    @Override public void apply(Project project) {}
}
