package com.mendelev.mpos.core.access

enum class AdminAccess { FULL, TEMPORARY }
enum class AdminCapability { GENERAL, NETWORK, MANAGEMENT, ANALYTICS, PRODUCT_VALUES, BACKUP }

fun AdminState.permits(capability: AdminCapability): Boolean = active &&
    (access==AdminAccess.FULL || capability==AdminCapability.GENERAL)
