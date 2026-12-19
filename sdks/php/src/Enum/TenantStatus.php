<?php

declare(strict_types=1);

namespace Netivot\Sdk\Enum;

enum TenantStatus: string
{
    case ACTIVE = 'ACTIVE';
    case SUSPENDED = 'SUSPENDED';
}
