package com.yang.armops.poses;

import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.robots.RobotLiveState;
import com.yang.armops.robots.RobotService;
import com.yang.armops.robots.RobotStateRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class PoseService {
    private final PoseRepository poseRepository;
    private final RobotService robotService;
    private final RobotStateRegistry stateRegistry;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<PoseDto> list() {
        return poseRepository.findAll(Sort.by("name")).stream().map(PoseDto::from).toList();
    }

    @Transactional
    public PoseDto create(CreatePoseRequest request) {
        return save(request.name(), request.joints(), "typed");
    }

    @Transactional
    public PoseDto teach(TeachPoseRequest request) {
        var robot = robotService.find(request.robotId());
        var live = stateRegistry.get(robot.getId())
                .filter(RobotLiveState::online)
                .orElseThrow(() -> new ConflictException(robot.getName() + " is offline"));
        if (live.joints().size() != 6) {
            throw new ConflictException(robot.getName() + " is not reporting joint states");
        }
        return save(request.name(), live.joints(), "taught on " + robot.getName());
    }

    @Transactional
    public void delete(Long id) {
        var pose = poseRepository.findById(id).orElseThrow(() -> new NotFoundException("Pose " + id + " not found"));
        poseRepository.delete(pose);
        poseRepository.flush(); // surface "still used by a mission" as 409 here, not at commit
        auditService.record("POSE_DELETED", "pose", id, pose.getName());
    }

    private PoseDto save(String name, List<Double> joints, String how) {
        if (poseRepository.existsByName(name)) {
            throw new ConflictException("A pose named " + name + " already exists");
        }
        var pose = new Pose();
        pose.setName(name);
        pose.setJoints(joints);
        pose.setCreatedBy(CurrentUser.id());
        poseRepository.save(pose);
        auditService.record("POSE_CREATED", "pose", pose.getId(), how + " " + joints);
        return PoseDto.from(pose);
    }
}
