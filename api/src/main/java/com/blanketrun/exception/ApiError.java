package com.blanketrun.exception;

import java.util.Map;

public record ApiError(String code, String message, Map<String, Object> details) {}
