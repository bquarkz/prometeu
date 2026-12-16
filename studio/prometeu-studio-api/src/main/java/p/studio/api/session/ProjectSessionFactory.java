package p.studio.api.session;

import p.studio.api.project.ProjectReference;

public interface ProjectSessionFactory {
    /** Interactive product slice; implementations may defer agent and editor infrastructure. */
    default ProjectSession openForPlay(p.studio.api.project.ProjectReference project){return open(project);}
    ProjectSession open(ProjectReference projectReference);
}
