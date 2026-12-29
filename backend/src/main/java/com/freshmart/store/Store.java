package com.freshmart.store;

import java.util.UUID;

public record Store(UUID id, String slug, String displayName, boolean active) {}
