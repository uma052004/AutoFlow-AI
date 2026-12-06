package ai.autoflow.audit;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class AuditWriter {
    private final JdbcClient db;

    public AuditWriter(JdbcClient db) {
        this.db = db;
    }

    public record Actor(UUID memberId, String kind, String email, String role) {
        public static Actor human(UUID member, String email, String role) {
            return new Actor(member, "HUMAN", email, role);
        }

        public static Actor worker(UUID initiator) {
            return new Actor(initiator, "WORKER", null, null);
        }
    }

    public record Context(UUID enquiry, UUID run, UUID document, UUID approval,
                          String previousStatus, String nextStatus, Integer revision) {
        public static Context workspace() {
            return new Context(null, null, null, null, null, null, null);
        }

        public static Context enquiry(UUID id, String previous, String next) {
            return new Context(id, null, null, null, previous, next, null);
        }

        public static Context workflow(UUID enquiry, UUID run, String previous, String next) {
            return new Context(enquiry, run, null, null, previous, next, null);
        }

        public static Context knowledge(UUID document) {
            return new Context(null, null, document, null, null, null, null);
        }

        public static Context approval(UUID enquiry, UUID run, int revision, String previous, String next) {
            return new Context(enquiry, run, null, run, previous, next, revision);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void settings(UUID org, Actor actor, String action, String resourceType, UUID target) {
        db.sql("""
            insert into audit_events(org_id,actor_id,event_name,actor_kind,actor_email,actor_role,
                settings_resource_type,settings_resource_id)
            values(:org,:actor,:action,:kind,:email,:role,:type,:target)
            """).param("org", org).param("actor", actor.memberId()).param("action", action)
            .param("kind", actor.kind()).param("email", actor.email()).param("role", actor.role())
            .param("type", resourceType).param("target", target).update();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID org, Actor actor, String action, Context context) {
        db.sql("""
            insert into audit_events(org_id,actor_id,event_name,actor_kind,actor_email,actor_role,
                enquiry_id,workflow_run_id,knowledge_document_id,approval_id,previous_status,next_status,
                correlation_id,approval_revision)
            values(:org,:actor,:action,:kind,:email,:role,:enquiry,:run,:document,:approval,:previous,:next,:run,:revision)
            """).param("org", org).param("actor", actor.memberId()).param("action", action)
            .param("kind", actor.kind()).param("email", actor.email()).param("role", actor.role())
            .param("enquiry", context.enquiry()).param("run", context.run()).param("document", context.document())
            .param("approval", context.approval()).param("previous", context.previousStatus())
            .param("next", context.nextStatus()).param("revision", context.revision()).update();
    }
}
