package com.yang.armops.missions;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.poses.PoseRepository;
import com.yang.armops.programs.ProgramException;
import com.yang.armops.programs.ProgramParser;
import com.yang.armops.programs.ProgramPoses;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MissionService {
    static final int MAX_WORKSPACE_CHARS = 2_000_000;

    private final MissionRepository missionRepository;
    private final MissionRunRepository runRepository;
    private final PoseRepository poseRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public List<MissionDto> list() {
        return missionRepository.findAllWithSteps().stream().map(MissionDto::from).toList();
    }

    @Transactional(readOnly = true)
    public MissionDto get(Long id) {
        return MissionDto.from(find(id), true);
    }

    @Transactional
    public MissionDto create(CreateMissionRequest request) {
        requireUniqueName(request.name(), null);
        var mission = new Mission();
        mission.setName(request.name());
        mission.setDescription(request.description());
        mission.setCreatedBy(CurrentUser.id());
        mission.setUpdatedAt(Instant.now());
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

    /** New block program. The program is parsed and checked here, not trusted from the browser. */
    @Transactional
    public MissionDto createProgram(SaveProgramRequest request) {
        requireUniqueName(request.name(), null);
        var mission = new Mission();
        mission.setCreatedBy(CurrentUser.id());
        apply(mission, request);
        missionRepository.save(mission);
        auditService.record("PROGRAM_CREATED", "mission", mission.getId(), request.name());
        return MissionDto.from(mission, true);
    }

    @Transactional
    public MissionDto updateProgram(Long id, SaveProgramRequest request) {
        var mission = find(id);
        if (mission.getProgram() == null) {
            throw new ConflictException("Mission " + mission.getName() + " is a step list, not a block program");
        }
        requireUniqueName(request.name(), id);
        apply(mission, request);
        auditService.record("PROGRAM_UPDATED", "mission", id, request.name());
        return MissionDto.from(mission, true);
    }

    @Transactional
    public void delete(Long id) {
        var mission = find(id);
        if (runRepository.existsByMissionId(id)) {
            throw new ConflictException("Mission " + mission.getName() + " has run history and cannot be deleted");
        }
        missionRepository.delete(mission);
        auditService.record("MISSION_DELETED", "mission", id, mission.getName());
    }

    private void apply(Mission mission, SaveProgramRequest request) {
        var program = ProgramParser.parse(request.program());
        for (var poseId : ProgramPoses.referenced(program)) {
            if (!poseRepository.existsById(poseId)) {
                throw new ProgramException(null, "The program uses pose " + poseId + ", which no longer exists");
            }
        }
        var workspace = json(request.workspace());
        if (workspace.length() > MAX_WORKSPACE_CHARS) {
            throw new IllegalArgumentException("The block workspace is too large");
        }
        mission.setName(request.name());
        mission.setDescription(request.description());
        mission.setProgram(json(request.program()));
        mission.setWorkspace(workspace);
        mission.setUpdatedAt(Instant.now());
    }

    private void requireUniqueName(String name, Long exceptId) {
        missionRepository.findByName(name).filter(m -> !m.getId().equals(exceptId)).ifPresent(m -> {
            throw new ConflictException("A mission named " + name + " already exists");
        });
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid JSON");
        }
    }

    public Mission find(Long id) {
        return missionRepository.findWithSteps(id)
                .orElseThrow(() -> new NotFoundException("Mission " + id + " not found"));
    }
}
