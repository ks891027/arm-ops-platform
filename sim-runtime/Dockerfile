# One container = one simulated arm: MoveIt 2 + ros2_control mock hardware + HTTP bridge.
FROM moveit/moveit2:humble-release

# Keep DDS traffic inside the container: a simulated arm must never be visible
# on (or talk to) the network where real robots run.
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
