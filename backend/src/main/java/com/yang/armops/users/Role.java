package com.yang.armops.users;

/** VIEWER < OPERATOR < ADMIN (see SecurityConfig#roleHierarchy). */
public enum Role {
    VIEWER,     // watch robots, missions, history
    OPERATOR,   // + teach poses, build missions, start / cancel runs, upload files
    ADMIN       // + manage robots and users, read the audit log
}
