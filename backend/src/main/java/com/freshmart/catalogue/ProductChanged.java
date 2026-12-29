package com.freshmart.catalogue;

import java.util.UUID;

/** Published inside the catalogue transaction whenever searchable product data changes (name, translations, aliases, active flag). */
public record ProductChanged(UUID storeId, UUID productId) {}
