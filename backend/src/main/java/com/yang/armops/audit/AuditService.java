package com.yang.armops.audit;

import com.yang.armops.auth.AuthUser;
import com.yang.armops.auth.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Append-only "who did what". Called explicitly from services at the point
 * where an action is decided, so the log joins the same transaction: if the
 * action rolls back, so does its audit entry.
 */
@Service
@RequiredArgsConstructor
public class AuditService {
    private final AuditLogRepository repository;

    /** Records an action by the user of the current request (or "system" in background threads). */
    @Transactional
    public void record(String action, String targetType, Object targetId, String detail) {
        var user = CurrentUser.get();
        save(user.map(AuthUser::id).orElse(null), user.map(AuthUser::email).orElse("system"),
                action, targetType, targetId, detail);
    }

    @Transactional
    public void recordFor(Long actorId, String actorEmail, String action, String targetType,
                          Object targetId, String detail) {
        save(actorId, actorEmail, action, targetType, targetId, detail);
    }

    @Transactional
    public void recordAnonymous(String claimedEmail, String action, String targetType,
                                Object targetId, String detail) {
        save(null, claimedEmail, action, targetType, targetId, detail);
    }

    @Transactional(readOnly = true)
    public Page<AuditLogDto> search(String action, Pageable pageable) {
        var page = action == null || action.isBlank()
                ? repository.findAllByOrderByIdDesc(pageable)
                : repository.findByActionOrderByIdDesc(action, pageable);
        return page.map(AuditLogDto::from);
    }

    private void save(Long actorId, String actorEmail, String action, String targetType,
                      Object targetId, String detail) {
        var log = new AuditLog();
        log.setActorId(actorId);
        log.setActorEmail(actorEmail);
        log.setAction(action);
        log.setTargetType(targetType);
        log.setTargetId(targetId == null ? null : targetId.toString());
        log.setDetail(detail == null ? null : detail.substring(0, Math.min(detail.length(), 1000)));
        repository.save(log);
    }
}
