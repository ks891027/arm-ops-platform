package com.yang.armops.poses;

import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.gateway.TcpPose;
import com.yang.armops.models.RobotModel;
import com.yang.armops.models.RobotModelRepository;
import com.yang.armops.robots.RobotLiveState;
import com.yang.armops.robots.RobotService;
import com.yang.armops.robots.RobotStateRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Saved poses, shared by every arm. A pose keeps its joint angles (only usable
 * by arms with the same number of joints) and, when it was taught on a
 * simulated arm, where the tool was in the world: any arm can be sent there.
 */
@Service
@RequiredArgsConstructor
public class PoseService {
    private final PoseRepository poseRepository;
    private final RobotService robotService;
    private final RobotStateRegistry stateRegistry;
    private final RobotModelRepository modelRepository;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<PoseDto> list() {
        var models = modelRepository.findAll().stream().collect(Collectors.toMap(RobotModel::getId, Function.identity()));
        return poseRepository.findAll(Sort.by("name")).stream().map(p -> dto(p, models)).toList();
    }

    @Transactional
    public PoseDto create(CreatePoseRequest request) {
        if (request.modelId() != null && !modelRepository.existsById(request.modelId())) {
            throw new NotFoundException("Robot model " + request.modelId() + " not found");
        }
        return save(request.name(), request.joints(), null, request.modelId(), "typed");
    }

    /** Saves where a simulated arm is now: joints and tool position. */
    @Transactional
    public PoseDto teach(TeachPoseRequest request) {
        var robot = robotService.find(request.robotId());
        var live = stateRegistry.get(robot.getId())
                .filter(RobotLiveState::online)
                .orElseThrow(() -> new ConflictException(robot.getName() + " is not simulating"));
        if (live.joints() == null || live.joints().isEmpty()) {
            throw new ConflictException(robot.getName() + " is not reporting joint states yet");
        }
        return save(request.name(), live.joints(), live.tcp(), robot.getModelId(), "taught on " + robot.getName());
    }

    @Transactional
    public void delete(Long id) {
        var pose = poseRepository.findById(id).orElseThrow(() -> new NotFoundException("Pose " + id + " not found"));
        poseRepository.delete(pose);
        poseRepository.flush(); // surface "still used by a mission" as 409 here, not at commit
        auditService.record("POSE_DELETED", "pose", id, pose.getName());
    }

    private PoseDto save(String rawName, List<Double> joints, TcpPose tcp, Long modelId, String how) {
        var name = rawName.trim();   // check and store the same name, or " Home" slips past the check
        if (poseRepository.existsByName(name)) {
            throw new ConflictException("A pose named " + name + " already exists");
        }
        var pose = new Pose();
        pose.setName(name);
        pose.setJoints(joints);
        pose.setTcp(tcp);
        pose.setModelId(modelId);
        pose.setCreatedBy(CurrentUser.id());
        poseRepository.save(pose);
        auditService.record("POSE_CREATED", "pose", pose.getId(), how + " " + joints);
        return dto(pose, modelId == null ? Map.of() : modelRepository.findById(modelId).map(m -> Map.of(m.getId(), m)).orElse(Map.of()));
    }

    private static PoseDto dto(Pose pose, Map<Long, RobotModel> models) {
        var model = pose.getModelId() == null ? null : models.get(pose.getModelId());
        return PoseDto.from(pose, model == null ? null : model.getName());
    }
}
