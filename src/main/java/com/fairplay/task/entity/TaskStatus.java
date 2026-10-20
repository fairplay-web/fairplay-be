package com.fairplay.task.entity;

public enum TaskStatus {
    TODO,
    IN_PROGRESS,
    REVISING,
    DONE;

    public boolean isEditable() {
        return this != DONE;
    }

    public boolean canComplete() {
        return this == IN_PROGRESS || this == REVISING;
    }

    public boolean canChangeTo(TaskStatus target) {
        return switch (this) {
            case TODO -> target == TODO || target == IN_PROGRESS;
            case IN_PROGRESS -> target == IN_PROGRESS || target == TODO || target == DONE;
            case DONE -> target == REVISING;
            case REVISING -> target == REVISING || target == DONE;
        };
    }
}
