package app.versta.translate.ui.component

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.versta.translate.R
import app.versta.translate.adapter.inbound.TranslateBubbleShortcut
import app.versta.translate.adapter.outbound.ExternalLanguageModelsMemoryRepository
import app.versta.translate.adapter.outbound.LanguageMemoryRepository
import app.versta.translate.adapter.outbound.LanguagePreferenceMemoryRepository
import app.versta.translate.core.entity.AutoDetectLanguage
import app.versta.translate.core.entity.Language
import app.versta.translate.core.entity.LanguageOption
import app.versta.translate.core.model.LanguageType
import app.versta.translate.core.model.LanguageViewModel
import app.versta.translate.ui.theme.spacing
import kotlinx.coroutines.launch

@Composable
fun MinimalLanguageSelector(
    languageViewModel: LanguageViewModel,
    modifier: Modifier = Modifier,
    onLanguageSwapStart: () -> Long = { 0L },
    onLanguageSwap: (Long, Boolean) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val swapScope = rememberCoroutineScope()

    val sourceLanguage by languageViewModel.sourceLanguage.collectAsStateWithLifecycle(null)
    val targetLanguage by languageViewModel.targetLanguage.collectAsStateWithLifecycle(null)

    val autoDetectLanguage by languageViewModel.autoDetectLanguage.collectAsStateWithLifecycle(null)

    val canSwapLanguages by languageViewModel.canSwapLanguages.collectAsStateWithLifecycle(false)

    LaunchedEffect(targetLanguage) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@LaunchedEffect
        }

        if (targetLanguage == null) {
            return@LaunchedEffect
        }

        TranslateBubbleShortcut.updateShortcutIcon(context, targetLanguage!!)
    }

    Box(
        modifier =
            Modifier
                .then(modifier),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.extraLarge,
                    ),
        ) {
            MinimalLanguageSelectorButton(
                context = context,
                language = sourceLanguage,
                autoDetectLanguage = autoDetectLanguage,
                text = stringResource(R.string.select_language),
                onClick = { languageViewModel.setLanguageSelectionState(LanguageType.Source) },
                modifier = Modifier.weight(1f),
                contentPadding =
                    PaddingValues(
                        start = MaterialTheme.spacing.large,
                        top = MaterialTheme.spacing.medium,
                        end = MaterialTheme.spacing.extraLarge,
                        bottom = MaterialTheme.spacing.medium,
                    ),
                shape =
                    RoundedCornerShape(
                        topStart = MaterialTheme.shapes.extraLarge.topStart,
                        topEnd = CornerSize(0.dp),
                        bottomStart = MaterialTheme.shapes.extraLarge.bottomStart,
                        bottomEnd = CornerSize(0.dp),
                    ),
            )

            MinimalLanguageSelectorButton(
                context = context,
                language = targetLanguage,
                autoDetectLanguage = null,
                text = stringResource(R.string.select_language),
                onClick = { languageViewModel.setLanguageSelectionState(LanguageType.Target) },
                modifier = Modifier.weight(1f),
                contentPadding =
                    PaddingValues(
                        start = MaterialTheme.spacing.extraLarge,
                        top = MaterialTheme.spacing.medium,
                        end = MaterialTheme.spacing.large,
                        bottom = MaterialTheme.spacing.medium,
                    ),
                shape =
                    RoundedCornerShape(
                        topStart = CornerSize(0.dp),
                        topEnd = MaterialTheme.shapes.extraLarge.topEnd,
                        bottomStart = CornerSize(0.dp),
                        bottomEnd = MaterialTheme.shapes.extraLarge.bottomEnd,
                    ),
            )
        }

        Box(
            modifier =
                Modifier
                    .matchParentSize(),
        ) {
            val dividerColor =
                if (canSwapLanguages) {
                    MaterialTheme.colorScheme.surface
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                }

            VerticalDivider(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .padding(MaterialTheme.spacing.small),
                color = dividerColor,
            )
            FilledIconButton(
                enabled = canSwapLanguages,
                onClick = {
                    val swapId = onLanguageSwapStart()
                    val job = languageViewModel.swapLanguages()
                    job.invokeOnCompletion { cause ->
                        swapScope.launch {
                            onLanguageSwap(swapId, cause == null)
                        }
                    }
                },
                modifier =
                    Modifier
                        .size(MaterialTheme.spacing.extraLarge)
                        .align(Alignment.Center),
                colors =
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        disabledContainerColor =
                            MaterialTheme.colorScheme.surfaceContainerHighest.copy(
                                alpha = 1f,
                            ),
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .3f),
                    ),
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.rounded_sync_alt_24),
                    contentDescription = stringResource(R.string.swap_languages),
                    modifier = Modifier.size(MaterialTheme.spacing.medium),
                )
            }
        }
    }
}

@Composable
fun MinimalLanguageSelectorButton(
    modifier: Modifier = Modifier,
    context: Context,
    language: LanguageOption?,
    autoDetectLanguage: Language?,
    text: String,
    onClick: () -> Unit,
    contentPadding: PaddingValues =
        PaddingValues(
            MaterialTheme.spacing.large,
            MaterialTheme.spacing.medium,
        ),
    shape: CornerBasedShape = MaterialTheme.shapes.extraLarge,
) {
    Button(
        onClick = onClick,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
        shape = shape,
        contentPadding = contentPadding,
        modifier =
            Modifier
                .height(intrinsicSize = IntrinsicSize.Min)
                .then(modifier),
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.small),
                modifier = Modifier.fillMaxSize(),
            ) {
                when (language) {
                    is AutoDetectLanguage -> {
                        Box(
                            modifier =
                                Modifier
                                    .background(
                                        MaterialTheme.colorScheme.surfaceContainerHighest,
                                        MaterialTheme.shapes.extraLarge,
                                    ).requiredSize(MaterialTheme.spacing.large)
                                    .clip(MaterialTheme.shapes.large),
                        ) {
                            if (autoDetectLanguage != null) {
                                val flagDrawable = autoDetectLanguage.getFlagDrawable(context)

                                Image(
                                    painter = painterResource(flagDrawable),
                                    contentDescription =
                                        stringResource(
                                            R.string.flag,
                                            autoDetectLanguage.name,
                                        ),
                                    modifier =
                                        Modifier
                                            .alpha(0.4f)
                                            .fillMaxSize(),
                                )
                            }

                            Icon(
                                imageVector = ImageVector.vectorResource(R.drawable.rounded_wand_stars_24),
                                contentDescription = stringResource(R.string.detect_language),
                                modifier =
                                    Modifier
                                        .requiredSize(16.dp)
                                        .align(Alignment.Center),
                            )
                        }
                    }

                    is Language -> {
                        val flagDrawable = language.getFlagDrawable(context)
                        Image(
                            painter = painterResource(flagDrawable),
                            contentDescription =
                                stringResource(
                                    R.string.flag,
                                    language.name,
                                ),
                            modifier =
                                Modifier
                                    .requiredSize(MaterialTheme.spacing.large)
                                    .clip(MaterialTheme.shapes.large),
                        )
                    }

                    else -> {}
                }

                Text(
                    text = language?.name ?: text,
                    style = MaterialTheme.typography.labelLarge,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
@Preview(showBackground = true)
fun MinimalLanguageSelectorPreview() =
    MinimalLanguageSelector(
        languageViewModel =
            LanguageViewModel(
                context = LocalContext.current,
                languageRepository = LanguageMemoryRepository(),
                languagePreferenceRepository = LanguagePreferenceMemoryRepository(),
                externalLanguageModelsRepository = ExternalLanguageModelsMemoryRepository(),
            ),
    )
