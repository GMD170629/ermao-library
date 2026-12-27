package com.ermao.library.features.library.application

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ermao.library.features.content.BookDisplayStore
import com.ermao.library.features.content.rememberBookDisplayStore
import com.ermao.library.shared.modules.library.BookDisplayPreference
import com.ermao.library.shared.modules.library.BooksQuery
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.LibraryPage
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.library.createContentRequestContext
import com.ermao.library.shared.modules.library.domain.BookSummary
import com.ermao.library.visual.fixtureRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookDisplayPreferencesInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun recreatedLibraryUsesSavedSortOnItsFirstQueryAndKeepsShelfChoicesSeparate() {
        val context = createContentRequestContext(
            "display-fixture", "Fixture", "https://display-fixture.invalid", "display-fixture", false, "fixture", 1,
        )
        val queries = mutableListOf<BooksQuery>()
        val repository = object : ContentRepository by fixtureRepository {
            override suspend fun loadBooks(context: ContentRequestContext, query: BooksQuery): ContentResult<LibraryPage<BookSummary>> {
                queries += query
                return ContentResult.Content(LibraryPage(emptyList(), 1, 24, 0, 1))
            }
        }
        val generation = mutableStateOf(0)
        lateinit var model: LibraryViewModel
        lateinit var firstShelf: BookDisplayStore
        lateinit var secondShelf: BookDisplayStore
        compose.setContent {
            key(generation.value) {
                val library = rememberBookDisplayStore(context.namespace)
                firstShelf = rememberBookDisplayStore(context.namespace, "first")
                secondShelf = rememberBookDisplayStore(context.namespace, "second")
                model = viewModel(
                    key = "display-fixture-${generation.value}",
                    factory = LibraryViewModel.factory(repository, context, library) { error("Unexpected authentication") },
                )
            }
        }
        val recent = BookDisplayPreference(LibrarySort.RecentlyRead, LibraryViewMode.List)
        val original = BookDisplayPreference(null, LibraryViewMode.Grid)
        compose.runOnIdle {
            firstShelf.save(recent)
            secondShelf.save(original)
            model.selectSort(LibrarySort.Title)
            val requestsBeforeLayoutChange = queries.size
            model.selectViewMode(LibraryViewMode.Grid)
            model.selectViewMode(LibraryViewMode.List)
            assertEquals(requestsBeforeLayoutChange, queries.size)
            model.applyFilter(ReadingStatus.Finished)
        }
        compose.runOnIdle {
            assertEquals(ReadingStatus.Finished, queries.last().filters.readingStatus)
            queries.clear()
            generation.value++
        }
        compose.runOnIdle {
            assertEquals(LibrarySort.Title, queries.single().sort)
            assertNull(queries.single().filters.readingStatus)
            assertEquals(LibraryViewMode.List, model.uiState.value.current.viewMode)
            assertEquals(recent, firstShelf.read())
            assertEquals(original, secondShelf.read())
        }
    }
}
