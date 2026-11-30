package com.yang.armops.robots;

import com.yang.armops.audit.AuditService;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class RobotService {
    private final RobotRepository robotRepository;
    private final RobotEventRepository eventRepository;
    private final RobotStateRegistry stateRegistry;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<RobotDto> list() {
        return robotRepository.findAll(Sort.by("name")).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public RobotDto get(Long id) {
        return toDto(find(id));
    }

    @Transactional
    public RobotDto create(CreateRobotRequest request) {
        if (robotRepository.existsByName(request.name())) {
            throw new ConflictException("A robot named " + request.name() + " already exists");
        }
        var robot = new Robot();
        robot.setName(request.name());
        robot.setBaseUrl(request.baseUrl());
        robotRepository.save(robot);
        auditService.record("ROBOT_CREATED", "robot", robot.getId(), request.baseUrl());
        return toDto(robot);
    }

    @Transactional
    public RobotDto setEnabled(Long id, boolean enabled) {
        var robot = find(id);
        if (robot.getModelId() != null) {
            throw new ConflictException(robot.getName() + " is a simulated arm: start or stop its simulation instead");
        }
        robot.setEnabled(enabled);
        auditService.record(enabled ? "ROBOT_ENABLED" : "ROBOT_DISABLED", "robot", id, null);
        return toDto(robot);
    }

    @Transactional(readOnly = true)
    public Page<RobotEventDto> events(Long robotId, Pageable pageable) {
        find(robotId);
        return eventRepository.findByRobotIdOrderByIdDesc(robotId, pageable).map(RobotEventDto::from);
    }

    @Transactional
    public void recordEvent(Long robotId, String status, String previousStatus) {
        var event = new RobotEvent();
        event.setRobotId(robotId);
        event.setStatus(status);
        event.setPreviousStatus(previousStatus);
        eventRepository.save(event);
    }

    public Robot find(Long id) {
        return robotRepository.findById(id).orElseThrow(() -> new NotFoundException("Robot " + id + " not found"));
    }

    private RobotDto toDto(Robot robot) {
        return RobotDto.from(robot, stateRegistry.get(robot.getId()).orElse(null));
    }
}
