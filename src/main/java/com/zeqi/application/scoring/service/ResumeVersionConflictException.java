package com.zeqi.application.scoring.service;

/** 区分版本冲突和存储故障。 */
public final class ResumeVersionConflictException extends IllegalStateException {
    public ResumeVersionConflictException(String message) { super(message); }
    public ResumeVersionConflictException() {
        this("简历已在其他页面更新，请保留当前修改，刷新后再操作");
    }
}
