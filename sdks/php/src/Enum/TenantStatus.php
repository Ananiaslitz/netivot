<?php

declare(strict_types=1);

namespace KtorSec\Sdk\Enum;

enum TenantStatus: string
{
    case ACTIVE = 'ACTIVE';
    case SUSPENDED = 'SUSPENDED';
}
