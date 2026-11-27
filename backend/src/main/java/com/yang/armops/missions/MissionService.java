package com.yang.armops.missions;

import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.poses.PoseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class MissionService {
    private final MissionRepository missionRepository;
    private final PoseRepository poseRepository;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<MissionDto> list() {
        return missionRepository.findAllWithSteps().stream().map(MissionDto::from).toList();
    }

    @Transactional(readOnly = true)
    public MissionDto get(Long id) {
        return MissionDto.from(find(id));
    }

    @Transactional
    public MissionDto create(CreateMissionRequest request) {
        if (missionRepository.existsByName(request.name())) {
            throw new ConflictException("A mission named " + request.name() + " already exists");
        }
        var mission = new Mission();
        mission.setName(request.name());
        mission.setDescription(request.description());
        mission.setCreatedBy(CurrentUser.id());
        for (var stepRequest : request.steps()) {
            var pose = poseRepository.findById(stepRequest.poseId())
                    .orElseThrow(() -> new NotFoundException("Pose " + stepRequest.poseId() + " not found"));
            var step = new MissionStep();
            step.setPose(pose);
            step.setSpeed(stepRequest.speed());
            mission.addStep(step);
        }
        missionRepository.save(mission);
        auditService.record("MISSION_CREATED", "mission", mission.getId(), mission.getSteps().size() + " steps");
        return MissionDto.from(mission);
    }

    Mission find(Long id) {
        return missionRepository.findWithSteps(id)
                .orElseThrow(() -> new NotFoundException("Mission " + id + " not found"));
    }
}
