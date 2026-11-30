# One container = one simulated arm: MoveIt 2 + ros2_control mock hardware + HTTP bridge.
#
# Based on the official multi-arch ROS image (amd64 + arm64), so the same
# Dockerfile builds natively on Linux / Windows PCs and on Apple Silicon Macs.
FROM ros:humble-ros-base

# MoveIt (move_group, Pilz, OMPL, KDL), ros2_control mock hardware, and the
# open-source arm descriptions offered as samples (BSD / Apache licensed).
RUN apt-get update && apt-get install -y --no-install-recommends \
        ros-humble-moveit-ros-move-group \
        ros-humble-moveit-planners-ompl \
        ros-humble-pilz-industrial-motion-planner \
        ros-humble-moveit-kinematics \
        ros-humble-moveit-simple-controller-manager \
        ros-humble-ros2-control \
        ros-humble-ros2-controllers \
        ros-humble-robot-state-publisher \
        ros-humble-tf2-ros \
        ros-humble-xacro \
        ros-humble-moveit-resources-panda-description \
        ros-humble-moveit-resources-fanuc-description \
        ros-humble-moveit-resources-prbt-support \
        ros-humble-ur-description \
        ros-humble-kortex-description \
    && rm -rf /var/lib/apt/lists/*

# Keep DDS traffic inside the container: a simulated arm must never be visible
# on (or talk to) any other ROS 2 system on the network.
ENV ROS_LOCALHOST_ONLY=1 \
    ROS_DOMAIN_ID=42 \
    ARMOPS_PORT=8090 \
    ARMOPS_WORK_DIR=/tmp/armops-sim \
    PYTHONUNBUFFERED=1

WORKDIR /app
COPY sim_runtime sim_runtime
COPY samples samples

EXPOSE 8090
HEALTHCHECK --interval=10s --timeout=3s CMD python3 -c "import urllib.request; urllib.request.urlopen('http://localhost:8090/healthz')"
CMD ["bash", "-c", "source /opt/ros/humble/setup.bash && exec python3 -m sim_runtime.runtime"]
