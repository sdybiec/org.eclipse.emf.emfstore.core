package org.eclipse.emf.emfstore.internal.server.core.lockmanager;

import java.util.concurrent.Semaphore;

import org.eclipse.emf.emfstore.internal.server.model.ProjectId;
import org.eclipse.emf.emfstore.internal.server.model.SessionId;

public class ProjectLock extends Semaphore {

	private static final long serialVersionUID = -7189328708405902131L;
	ProjectId projectId;
	SessionId sessionId;

	public ProjectLock() {
		super(1);
	}

	public ProjectId getProjectId() {
		return projectId;
	}

	public void setProjectId(ProjectId projectId) {
		this.projectId = projectId;
	}

	public SessionId getSessionId() {
		return sessionId;
	}

	public void setSessionId(SessionId sessionId) {
		this.sessionId = sessionId;
	}

}
