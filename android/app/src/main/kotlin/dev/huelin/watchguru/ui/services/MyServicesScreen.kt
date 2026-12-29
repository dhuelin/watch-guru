package dev.huelin.watchguru.ui.services

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.StreamingServiceResponse
import dev.huelin.watchguru.data.alphabeticalServices
import dev.huelin.watchguru.data.matchingServices
import dev.huelin.watchguru.data.popularServices
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.UiState

/**
 * Which services the user pays for.
 *
 * The services of the user's country (#537): the most popular there first,
 * then all of them A to Z, and a search field above. A country can still carry
 * sixty services, and the one you pay for should be a few letters away rather
 * than a long scroll.
 *
 * Nothing on this screen says it affects anything beyond ordering, because it
 * does not. It is deliberately not a filter: hiding titles the user cannot
 * stream today would hide the thing they were looking for the week before it
 * arrives on their service.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyServicesScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MyServicesViewModel = hiltViewModel(),
) {
    val all by viewModel.all.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_my_services)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        when (val current = all) {
            is UiState.Loading, is UiState.Refreshing -> Column(
                modifier = Modifier.fillMaxSize().padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) { CircularProgressIndicator() }

            is UiState.Error -> ErrorView(
                failure = current.failure,
                onRetry = viewModel::load,
                modifier = Modifier.padding(padding),
            )

            is UiState.Empty -> Text(
                text = stringResource(R.string.my_services_none_available),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(padding).padding(16.dp),
            )

            is UiState.Content -> {
                val popular = popularServices(current.value)
                val all = alphabeticalServices(current.value)
                val hits = matchingServices(all, query)
                // The field above the list rather than its first row, so it
                // stays in reach after scrolling.
                Column(modifier = Modifier.padding(padding)) {
                    ServiceSearchField(
                        query = query,
                        onQuery = { query = it },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        if (query.isBlank()) {
                            item(key = "explainer") {
                                Text(
                                    text = stringResource(R.string.my_services_explainer),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            }
                            if (popular.isNotEmpty()) {
                                item(key = "popular-header") { SectionHeader(stringResource(R.string.services_popular)) }
                                items(popular, key = { "popular-${it.id}" }) { service ->
                                    ServiceRow(service, service.id in selected) { viewModel.toggle(service.id) }
                                }
                            }
                            item(key = "all-header") { SectionHeader(stringResource(R.string.services_all)) }
                            items(all, key = { it.id }) { service ->
                                ServiceRow(service, service.id in selected) { viewModel.toggle(service.id) }
                            }
                        } else if (hits.isEmpty()) {
                            item(key = "no-match") { NoServiceMatches(query) }
                        } else {
                            items(hits, key = { it.id }) { service ->
                                ServiceRow(service, service.id in selected) { viewModel.toggle(service.id) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun ServiceRow(
    service: StreamingServiceResponse,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    // No logo. The only artwork component here is Poster, which is fixed at a
    // 2:3 portrait ratio for exactly the thing it is named after; a service
    // logo is roughly square and would come out stretched. A name is what
    // somebody scans this list for anyway, and several seeded services carry
    // no logo at all.
    ListItem(
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = { onToggle() },
                modifier = Modifier.semantics { contentDescription = service.name },
            )
        },
        content = { Text(service.name) },
    )
}
