from fastapi import APIRouter

from app.api.typed_route import TypedContractRoute
from app.modules.auth.presentation.router import router as auth_router
from app.modules.automation.presentation.http import router as automation_router
from app.modules.backup.presentation.http import router as backup_router
from app.modules.download.presentation.http import router as download_router
from app.modules.download.presentation.transfers import router as transfers_router
from app.modules.feedback.presentation import router as feedback_router
from app.modules.imports.presentation.http import router as imports_router
from app.modules.kindle.presentation.http import router as kindle_router
from app.modules.library.presentation.admin_analytics import (
    router as admin_analytics_router,
)
from app.modules.library.presentation.admin_catalog import (
    router as admin_catalog_router,
)
from app.modules.library.presentation.admin_folders import (
    router as admin_folders_router,
)
from app.modules.library.presentation.admin_health import (
    router as admin_health_router,
)
from app.modules.library.presentation.admin_maintenance import (
    router as admin_maintenance_router,
)
from app.modules.library.presentation.admin_metadata import (
    router as admin_metadata_router,
)
from app.modules.library.presentation.admin_overview import (
    router as admin_overview_router,
)
from app.modules.library.presentation.http import router as library_router
from app.modules.media.presentation.http import router as media_router
from app.modules.metadata.presentation.http import router as metadata_router
from app.modules.mobile.presentation.http import router as mobile_router
from app.modules.opds.presentation.settings_http import router as opds_settings_router
from app.modules.organize.presentation.admin_selection import (
    router as admin_selection_router,
)
from app.modules.organize.presentation.http import router as organize_router
from app.modules.reader.presentation.router import router as reader_router
from app.modules.shelf.presentation.http import router as shelf_router
from app.modules.sources.presentation.http import router as sources_router
from app.modules.system.presentation.router import router as system_router
from app.modules.updates.presentation.http import router as updates_router

api_router = APIRouter(route_class=TypedContractRoute)
api_router.include_router(auth_router)
api_router.include_router(automation_router)
api_router.include_router(backup_router)
api_router.include_router(reader_router)
api_router.include_router(system_router)
api_router.include_router(opds_settings_router)
api_router.include_router(metadata_router)
api_router.include_router(mobile_router)
api_router.include_router(imports_router)
api_router.include_router(media_router)
api_router.include_router(library_router)
api_router.include_router(admin_overview_router)
api_router.include_router(admin_analytics_router)
api_router.include_router(admin_maintenance_router)
api_router.include_router(admin_catalog_router)
api_router.include_router(admin_metadata_router)
api_router.include_router(admin_folders_router)
api_router.include_router(admin_health_router)
api_router.include_router(download_router)
api_router.include_router(transfers_router)
api_router.include_router(sources_router)
api_router.include_router(feedback_router)
api_router.include_router(shelf_router)
api_router.include_router(admin_selection_router)
api_router.include_router(organize_router)
api_router.include_router(kindle_router, tags=["kindle"])

api_router.include_router(updates_router)
