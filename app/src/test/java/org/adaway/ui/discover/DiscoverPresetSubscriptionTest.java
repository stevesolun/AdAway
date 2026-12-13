package org.adaway.ui.discover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class DiscoverPresetSubscriptionTest {
    @Test
    public void quickPresetQueuesImmediateUpdateAndReenablesExistingSources()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/discover/DiscoverFragment.kt");

        assertTrue("Preset subscription must enqueue the same update/apply worker as other flows.",
                source.contains("SourceUpdateService.enqueueUpdateNow(appContext)"));
        int commit = source.indexOf("sourceDao.applySourceSelection(source.id, true)");
        assertTrue("The source and its rule rows must be enabled in one selection transaction.", commit >= 0);
        assertTrue("VPN lookups must see the committed selection even while the download is waiting.",
                source.indexOf("invalidateVpnRulesCache()", commit) > commit &&
                        source.indexOf("invalidateVpnRulesCache()", commit) <
                                source.indexOf("SourceUpdateService.enqueueUpdateNow(appContext)"));
        assertTrue("Never-fetched preset sources must trigger an update.",
                source.contains("source.localModificationDate == null"));
        assertTrue("Previously failed preset sources must trigger an update.",
                source.contains("source.lastDownloadError != null"));
    }

    @Test
    public void quickPresetPersistsDurableActiveProfile()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/discover/DiscoverFragment.kt");
        String layout = readRepoFile(
                "app/src/main/res/layout/fragment_discover.xml");
        String store = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/FilterSetStore.kt");

        assertTrue("Quick preset application must save every preset URL into profile storage.",
                source.contains("profileUrls.add(entry.url)"));
        assertTrue("Quick preset application must persist the active preset profile.",
                source.contains("FilterSetStore.savePresetProfile(appContext, preset, profileUrls)"));
        assertTrue("FilterSetStore must persist an active profile key.",
                store.contains("KEY_ACTIVE_PROFILE"));
        assertTrue("FilterSetStore must expose named preset profiles.",
                store.contains("PROFILE_SAFE") &&
                        store.contains("PROFILE_BALANCED") &&
                        store.contains("PROFILE_AGGRESSIVE") &&
                        store.contains("PROFILE_CUSTOM"));
        assertTrue("FilterSetStore must persist profile URLs and schedules by stable ids.",
                store.contains("KEY_SET_IDS") &&
                        store.contains("KEY_SET_DISPLAY_PREFIX") &&
                        store.contains("KEY_SET_ID_PREFIX") &&
                        store.contains("KEY_SCHEDULE_ID_PREFIX") &&
                        store.contains("KEY_ACTIVE_PROFILE_ID"));
        assertTrue("FilterSetStore must lazily migrate legacy display-name keyed profiles.",
                store.contains("migrateLegacySets(prefs)") &&
                        store.contains("resolveSetId(") &&
                        store.contains("legacySetUrls"));
        assertTrue("Discover must expose a visible active-profile status line.",
                layout.contains("discoverProfileStatus"));
        assertTrue("Discover must derive profile status from current enabled sources.",
                source.contains("FilterProfileState.resolve(profileUrls, enabledUrls)"));
        assertTrue("Discover must reconcile exact saved-profile matches before rendering status.",
                source.contains("FilterSetStore.reconcileActiveProfile(appContext, enabledUrls)"));
        assertTrue("Discover must refresh profile status after preset application.",
                source.contains("updateProfileStatus()"));
        assertTrue("Discover profile status must distinguish extended customizations.",
                source.contains("R.string.filter_profile_status_extended"));
    }

    @Test
    public void discoverQuickActionsStayBetweenProfileAndBrowser()
            throws Exception {
        String layout = readRepoFile(
                "app/src/main/res/layout/fragment_discover.xml");

        int profile = layout.indexOf("discoverProfileStatus");
        int safe = layout.indexOf("chipDiscoverSafe");
        int balanced = layout.indexOf("chipDiscoverBalanced");
        int aggressive = layout.indexOf("chipDiscoverAggressive");
        int browser = layout.indexOf("discoverBrowserContainer");

        assertTrue("Discover must show profile status before quick actions.",
                profile >= 0 && profile < safe);
        assertFalse("Discover quick actions must not keep a removed AI chip.",
                layout.contains("chipDiscoverAskAi"));
        assertTrue("Preset chips must stay in the persistent Discover header.",
                safe < balanced && balanced < aggressive);
        assertFalse("Discover quick actions must wrap at large font instead of looking clipped.",
                layout.contains("<HorizontalScrollView"));
        assertTrue("Discover preset chips must live in a wrapping ChipGroup.",
                layout.contains("android:id=\"@+id/discoverPresetChipGroup\"") &&
                        layout.contains("app:singleLine=\"false\""));
        assertTrue("Quick actions must appear before the loading/list browser body.",
                aggressive < browser);
    }

    @Test
    public void quickPresetSnackbarUsesResourcesInsteadOfRawEnglish()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/discover/DiscoverFragment.kt");

        assertTrue(source.contains("R.plurals.filter_preset_added_updating"));
        assertTrue(source.contains("R.plurals.filter_preset_existing_updating"));
        assertTrue(source.contains("R.string.filter_preset_already_subscribed"));
        assertFalse("Quick preset snackbar must not hard-code added-list copy.",
                source.contains("\"Added \""));
        assertFalse("Quick preset snackbar must not hard-code already-subscribed copy.",
                source.contains("\"Already subscribed"));
    }

    @Test
    public void catalogAddSelectedSnackbarUsesPluralResource()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/discover/DiscoverCatalogFragment.kt");

        assertTrue(source.contains("R.plurals.filter_added_success_count"));
        assertTrue(source.contains("R.string.filter_preset_already_subscribed"));
        assertFalse("Catalog add-selected snackbar must not append counts by hand.",
                source.contains("getString(R.string.filter_added_success) + \" (\""));
    }

    @Test
    public void catalogPresetSelectionPersistsFullProfileAndManualSelectionBecomesCustom()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/discover/DiscoverCatalogFragment.kt");

        assertTrue("Catalog preset chips must remember which profile is being selected.",
                source.contains("selectedPresetProfile = FilterSetStore.normalizePresetProfile(preset)"));
        assertTrue("Catalog preset chips must save the full preset URL set, including already added rows.",
                source.contains("selectedProfileUrls.add(entry.url)"));
        assertTrue("Adding a catalog preset selection must persist the preset profile.",
                source.contains("FilterSetStore.savePresetProfile(appContext, profile, profileUrls)"));
        assertTrue("Manual catalog selections must persist as the custom profile.",
                source.contains("FilterSetStore.saveCustomProfile(appContext, profileUrls)"));
        assertTrue("Manual row or select-all changes must clear preset identity.",
                source.contains("markCustomSelection()") &&
                        source.contains("selectedPresetProfile = null"));
    }

    @Test
    public void sourceManualToggleAndSavedSetReconcileActiveProfile()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/HostsSourcesFragment.kt");

        String save = section(source, "private fun saveFilterSet(", "private fun promptApplyFilterSet(");
        int custom = save.indexOf("FilterSetStore.saveCustomProfile(appCtx, enabledUrls)");
        int named = save.indexOf("FilterSetStore.saveSet(appCtx, name, enabledUrls)");
        assertTrue("Saving a named set must snapshot committed selections and make that set active.",
                save.contains("hostsSourceDao().getEnabled()") && save.contains("executors.diskIO()")
                        && named >= 0 && save.indexOf("FilterSetStore.setActiveProfile(appCtx, name)") > named);
        int namedBranch = save.indexOf("} else {", custom);
        assertTrue("Saving a named set must not overwrite the custom profile first.",
                save.contains("if (FilterSetStore.PROFILE_CUSTOM == name)")
                        && custom >= 0 && namedBranch > custom && named > namedBranch);
        assertTrue("Saving a named set must reject reserved or duplicate display names.",
                source.contains("FilterSetStore.validateSetName(") &&
                        source.contains("R.string.filter_set_name_reserved") &&
                        source.contains("R.string.filter_set_name_duplicate"));
        assertTrue("Save dialog validation must stay inline and keep the dialog open.",
                source.contains(".create()") &&
                        source.contains("dialog.setOnShowListener {") &&
                        source.contains("layout.error = getString(error)") &&
                        source.contains("FilterSetStore.validateSetName(") &&
                        source.contains("dialog.dismiss()"));
        assertTrue("Empty names must show an inline validation error.",
                source.contains("R.string.filter_set_name_empty"));
        assertTrue("Applying any saved set must record it as the active profile.",
                source.contains("FilterSetStore.activateCommittedProfile(appCtx, confirmedId, enabledUrls)"));
        String model = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/HostsSourcesViewModel.kt");
        assertTrue("Manual source toggles must mark the active profile custom after saving.",
                model.indexOf("hostsSourceDao.applyGroupSelection(ids, enabled)") >= 0
                        && model.indexOf("FilterSetStore.markCustomProfile(getApplication())")
                            > model.indexOf("hostsSourceDao.applyGroupSelection(ids, enabled)"));
        assertTrue("Scheduling current selection must generate a real non-reserved saved-set name.",
                source.contains("createScheduledSelectionName()") &&
                        source.contains("filter_set_schedule_current_selection_saved_name") &&
                        source.contains("FilterSetStore.validateSetName(candidate, names)"));
        assertFalse("The visible Current selection placeholder must not be persisted as a saved set.",
                source.replaceAll("\\s+", " ").contains("val name = getString("
                        + "R.string.filter_set_schedule_current_selection) saveFilterSet(name)")
                        || source.contains("saveFilterSet(getString(R.string.filter_set_schedule_current_selection))"));
        assertTrue("Applying a saved set must preview impact before mutating sources.",
                source.contains("previewApplyFilterSet(arr[which])") &&
                        source.contains("showApplyFilterSetConfirmation(") &&
                        source.contains("FilterProfileDiff.resolve("));
        assertTrue("Missing saved sets must be refused before an empty URL set can disable lists.",
                source.contains("FilterSetStore.hasSet(appCtx, name)") &&
                        source.contains("FilterSetStore.hasSetUrls(appCtx, name)") &&
                        source.contains("R.string.filter_set_missing"));
        assertTrue("Empty saved sets must use a dedicated disable-all confirmation.",
                source.contains("showEmptyFilterSetConfirmation(") &&
                        source.contains("filter_set_apply_empty_title"));
        assertTrue("Missing-only saved sets must use a dedicated partial-profile confirmation.",
                source.contains("diff.isMissingOnlyProfile()") &&
                        source.contains("filter_set_apply_missing_only_title"));
        assertTrue("Exact no-op applies must branch on active saved-set identity.",
                source.contains("FilterSetStore.getActiveProfile(appCtx)") &&
                        source.contains("showNoChangeFilterSetDialog("));
        assertTrue("Already-active exact matches must close without mutating state.",
                source.contains("filter_set_apply_no_change_title") &&
                        source.contains("filter_set_apply_no_change_active_message"));
        assertTrue("Identity-only applies must be explicit active-set changes.",
                source.contains("filter_set_apply_set_active_message") &&
                        source.contains("filter_set_apply_set_active_button"));
        assertTrue("The confirmed apply must use the previewed URL set, not re-read profile data.",
                source.contains("applyFilterSet(name, targetUrls)") &&
                        source.contains("private fun applyFilterSet(name: String, enabledUrls: Set<String>)") &&
                        source.contains("applyConfirmedFilterSet(name, enabledUrls, id, diff, false)"));
        assertTrue("Confirmed saved-set apply must read a fresh source snapshot from the DAO.",
                source.contains("dao.applySourceSelections(enabledUrls)"));

        String dao = readRepoFile(
                "app/src/main/kotlin/org/adaway/db/dao/HostsSourceDao.kt");
        String transaction = section(dao.replaceAll("\\s+", " "),
                "@Transaction fun applySourceSelections(enabledUrls: Set<String>)", "private fun changeSelectedSource");
        assertTrue("Apply all rows in one transaction and publish aggregate counts once after the loop.",
                transaction.contains("for (source in getAll())")
                        && transaction.contains("changeSelectedSource(source.id, shouldEnable)")
                        && transaction.contains("} if (changed) invalidateRootExportForSelection()")
                        && transaction.indexOf("invalidateRootExportForSelection()")
                        == transaction.lastIndexOf("invalidateRootExportForSelection()"));

        String strings = readRepoFile("app/src/main/res/values/strings.xml");
        assertTrue("No-op copy must not claim the profile is already active.",
                strings.contains("No list changes. My Lists already matches this profile."));
        assertTrue("Missing-only copy must disclose that local lists will not match the profile.",
                strings.contains("No saved lists from this profile are on this device."));
    }

    @Test
    public void sourceSavedSetManagerSupportsRenameAndDelete()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/HostsSourcesFragment.kt");
        String menu = readRepoFile("app/src/main/res/menu/hosts_sources_menu.xml");
        String store = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/FilterSetStore.kt");
        String strings = readRepoFile("app/src/main/res/values/strings.xml");

        assertTrue("Sources menu must expose saved-set management.",
                menu.contains("action_hosts_manage_filter_sets") &&
                        source.contains("promptManageFilterSets()"));
        assertTrue("Manage dialog must filter out reserved preset profile names.",
                source.contains("FilterSetStore.isReservedSetName(name)"));
        assertTrue("Rename flow must validate against duplicate and reserved names.",
                source.contains("FilterSetStore.validateSetName(rawName, existingNames)") &&
                        source.contains("FilterSetStore.renameSet(requireContext(), name, newName)"));
        assertTrue("Delete flow must use an explicit confirmation.",
                source.contains("filter_set_delete_message") &&
                        source.contains("FilterSetStore.deleteSet(requireContext(), name)"));
        assertTrue("FilterSetStore must expose stable-id rename and delete APIs.",
                store.contains("fun renameSet(context: Context, oldName: String, newName: String): Boolean") &&
                        store.contains("fun deleteSet(context: Context, name: String): Boolean"));
        assertTrue("FilterSetStore delete must reset active deleted profiles to custom.",
                store.contains("KEY_ACTIVE_PROFILE_ID") &&
                        store.contains("PROFILE_CUSTOM"));
        assertTrue("Manage strings must be resource-backed.",
                strings.contains("menu_manage_filter_sets") &&
                        strings.contains("filter_set_renamed") &&
                        strings.contains("filter_set_deleted"));
    }

    @Test
    public void scheduleUiUsesLocalizedStringsAndPlurals()
            throws Exception {
        String hosts = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/HostsSourcesFragment.kt");
        String sourceEdit = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/source/SourceEditActivity.kt");
        String schedules = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/SchedulesActivity.kt");
        String picker = readRepoFile("app/src/main/kotlin/org/adaway/ui/hosts/SchedulePicker.kt");
        String strings = readRepoFile("app/src/main/res/values/strings.xml");

        assertTrue("Filter-set schedule snackbars must use a string resource.",
                hosts.contains("R.string.filter_set_schedule_applied"));
        assertFalse("Filter-set schedule snackbars must not hard-code English copy.",
                hosts.contains("\"Scheduled: \""));
        assertTrue("Schedule pickers must use localized weekday labels.",
                hosts.contains("SchedulePicker.forSet(") &&
                        sourceEdit.contains(".setItems(getWeekdayLabels())") &&
                        sourceEdit.contains("getDisplayName(TextStyle.FULL, Locale.getDefault())") &&
                        schedules.contains("SchedulePicker.forSet(") &&
                        picker.contains("getDisplayName(TextStyle.FULL,") &&
                        picker.contains("Locale.getDefault()"));
        assertFalse("Hosts schedule picker must not hard-code Monday.",
                hosts.contains("\"Monday\""));
        assertFalse("Source schedule picker must not hard-code Monday.",
                sourceEdit.contains("\"Monday\""));
        assertFalse("Schedules screen must not hard-code Monday.",
                schedules.contains("\"Monday\""));
        assertTrue("Scheduled set counts must use plurals.",
                schedules.contains("R.plurals.schedule_filter_sets_count"));
        assertTrue("Scheduled source counts must use plurals.",
                schedules.contains("R.plurals.schedule_sources_count"));
        assertFalse("Scheduled set count copy must not be concatenated.",
                schedules.contains("\"Scheduled sets: \""));
        assertFalse("Scheduled source count copy must not be concatenated.",
                schedules.contains("\"Scheduled sources: \""));
        assertTrue("String resources must define schedule confirmation copy.",
                strings.contains("filter_set_schedule_applied"));
        assertTrue("String resources must define scheduled set and source plurals.",
                strings.contains("schedule_filter_sets_count") &&
                        strings.contains("schedule_sources_count"));
    }

    @Test
    public void addSourceFlowKeepsSchedulingOutOfCreationSurface()
            throws Exception {
        String hosts = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/HostsSourcesFragment.kt");
        String sheet = readRepoFile("app/src/main/res/layout/hosts_add_options_sheet.xml");
        String sourceEdit = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/source/SourceEditActivity.kt");
        String sourceEditLayout = readRepoFile(
                "app/src/main/res/layout/source_edit_activity.xml");
        String sourceEditMenu = readRepoFile("app/src/main/res/menu/source_edit_menu.xml");
        String sourcesMenu = readRepoFile("app/src/main/res/menu/hosts_sources_menu.xml");

        String addSheetCode = section(hosts, "private fun showAddSourceOptions()", "override fun setEnabled(");

        assertTrue("Add source sheet must keep source-creation choices.",
                sheet.contains("@+id/browseCatalogOption") &&
                        sheet.contains("@+id/addCustomOption"));
        assertFalse("Add source sheet must not mix schedule management into creation.",
                sheet.contains("manageSchedulesOption") ||
                        sheet.contains("@string/menu_manage_schedules") ||
                        addSheetCode.contains("SchedulesActivity"));
        assertTrue("Scheduling must remain reachable from the Sources toolbar.",
                sourcesMenu.contains("action_hosts_manage_schedules") &&
                        hosts.contains("startActivity(Intent(requireContext(), SchedulesActivity::class.java))"));
        assertTrue("Source edit scheduling must be available only after a source exists.",
                sourceEditMenu.contains("auto_update_action") &&
                        sourceEdit.contains("menu.findItem(R.id.auto_update_action).isVisible = editing") &&
                        sourceEdit.contains("if (!editing) return false"));
        assertTrue("Source edit layout must keep advanced format controls for existing sources.",
                sourceEditLayout.contains("@+id/format_button_group") &&
                        sourceEditLayout.contains("@+id/redirected_hosts_checkbox"));
        assertTrue("Add-source mode must collapse advanced format and redirected-host controls.",
                sourceEdit.contains("if (!editing) hideAddSourceAdvancedControls()") &&
                        sourceEdit.contains("binding.formatTextView.visibility = View.GONE") &&
                        sourceEdit.contains("binding.formatButtonGroup.visibility = View.GONE") &&
                        sourceEdit.contains("binding.redirectedHostsCheckbox.visibility = View.GONE") &&
                        sourceEdit.contains("binding.redirectedHostsWarningTextView.visibility = View.GONE"));
        assertFalse("Add-source simplification must not remove the URL/File source type choice.",
                sourceEdit.contains("binding.typeTextView.visibility = View.GONE") ||
                        sourceEdit.contains("binding.typeButtonGroup.visibility = View.GONE"));
    }

    @Test
    public void filterListsBulkCommandsDoNotUseDestructiveSwitchSemantics()
            throws Exception {
        String source = directorySource();
        String layout = readRepoFile(
                "app/src/main/res/layout/fragment_discover_filterlists.xml");
        String rowLayout = readRepoFile(
                "app/src/main/res/layout/filterlists_import_item.xml");
        String strings = readRepoFile("app/src/main/res/values/strings_filter_catalog.xml");

        assertTrue("Selected-scope bulk actions must be grouped together.",
                layout.contains("filterlistsSelectedActionsRow"));
        assertTrue("All-directory bulk actions must be grouped separately.",
                layout.contains("filterlistsAllActionsRow"));
        assertTrue("Selected bulk add must be an explicit command button.",
                layout.contains("filterlistsSubscribeVisibleButton"));
        assertTrue("Selected bulk remove must be an explicit command button.",
                layout.contains("filterlistsRemoveVisibleButton"));
        assertTrue("All-directory bulk add must be an explicit command button.",
                layout.contains("filterlistsSubscribeAllButton"));
        assertTrue("All-directory bulk remove must be an explicit command button.",
                layout.contains("filterlistsRemoveAllButton"));
        assertTrue("Bulk actions must have a row container so empty states can hide them.",
                layout.contains("filterlistsBulkActionsRow"));
        assertTrue("Selected and all-directory actions must be visible in the copy.",
                strings.contains("Subscribe selected")
                        && strings.contains("Unsubscribe selected")
                        && strings.contains("Subscribe all")
                        && strings.contains("Unsubscribe all"));
        assertTrue("Selected bulk actions must be backed by row checkboxes.",
                rowLayout.contains("filterlistsItemSelectionCheckBox")
                        && source.contains("selectedListIds")
                        && source.contains("setFilterListSelected(summary, checked)"));
        assertFalse("Bulk add/remove must not be represented as one destructive switch.",
                layout.contains("filterlistsSubscribeAllSwitch"));
        assertTrue("Selected add button must call selected subscribe confirmation.",
                source.contains("filterlistsSubscribeVisibleButton.setOnClickListener { confirmSubscribeAll(false) }"));
        assertTrue("Selected remove button must call selected remove confirmation.",
                source.contains("filterlistsRemoveVisibleButton.setOnClickListener { confirmUnsubscribeAll(false) }"));
        assertTrue("All add button must call all-directory subscribe confirmation.",
                source.contains("filterlistsSubscribeAllButton.setOnClickListener { confirmSubscribeAll(true) }"));
        assertTrue("All remove button must call all-directory remove confirmation.",
                source.contains("filterlistsRemoveAllButton.setOnClickListener { confirmUnsubscribeAll(true) }"));
        assertTrue("Selected bulk command enablement must use checked row state.",
                source.contains("getSelectedSummariesForBulkScope()")
                        && source.contains("getSelectedIdsForBulkScope()")
                        && source.contains("filtered.count { it.id in selectedListIds }")
                        && source.contains("val hasSelection = selectedCount > 0")
                        && source.contains("filterlistsSelectedActionsRow.isVisible = hasSelection")
                        && source.contains("filterlistsAllActionsRow.isVisible = !hasSelection")
                        && source.contains("filterlistsClearSelection.setOnClickListener { selectedListIds.clear()")
                        && source.contains("filterlistsSubscribeVisibleButton.isEnabled = !busy && hasSelection")
                        && source.contains("filterlistsRemoveVisibleButton.isEnabled = !busy && hasSelection"));
        assertTrue("Selected bulk commands must stay responsive for visible cached rows.",
                source.contains("val directoryBlocking = directoryLoading && all.isEmpty()")
                        && source.contains("val busy = directoryBlocking || bulkOperationRunning"));
        assertFalse("Background directory refresh must not keep visible selected rows disabled.",
                source.contains("busy = directoryLoading || bulkOperationRunning"));
        assertTrue("Subscribed-only filter must be available without adding another tall row.",
                layout.contains("filterlistsShowSubscribedSwitch")
                        && strings.contains("Show subscribed")
                        && source.contains("filters.subscribedOnly = checked")
                        && source.contains("if (filters.subscribedOnly && !isSummarySubscribed(summary)) continue"));
        assertTrue("Compatible-only switch must keep a 48dp touch target.",
                xmlTagById(layout, "filterlistsCompatibleOnlySwitch")
                        .contains("android:minHeight=\"48dp\""));
        assertTrue("Subscribed-only switch must keep a 48dp touch target.",
                xmlTagById(layout, "filterlistsShowSubscribedSwitch")
                        .contains("android:minHeight=\"48dp\""));
        for (String buttonId : new String[]{"filterlistsSubscribeVisibleButton",
                "filterlistsRemoveVisibleButton", "filterlistsSubscribeAllButton",
                "filterlistsRemoveAllButton"}) {
            String button = xmlTagById(layout, buttonId);
            assertTrue(buttonId + " must keep a 48dp touch target.",
                    button.contains("android:minHeight=\"48dp\""));
            assertTrue(buttonId + " must retain compact labels and equal column sizing.",
                    button.contains("android:textSize=\"12sp\"")
                            && button.contains("android:layout_weight=\"1\""));
        }
        assertTrue("Local removals must remain visible even when the remote directory is unavailable.",
                source.contains("filterlistsBulkActionsRow.isVisible = "
                        + "all.isNotEmpty() || filtered.isNotEmpty() || bulkOperationRunning || subscriptions.byUrl.isNotEmpty()")
                        && source.contains("filterlistsRemoveAllButton.isEnabled = "
                        + "!bulkOperationRunning && !removalRunning && subscriptions.byUrl.isNotEmpty()"));
        assertFalse("Subscribe-all switch must not use any-subscription state as checked.",
                source.contains("setSubscribeAllSwitchChecked(hasFilterListsSubscriptions())"));
    }

    @Test
    public void filterListsSubscribedRowsOpenExistingSourceInsteadOfAddFlow()
            throws Exception {
        String source = directorySource();

        assertTrue("Only the bound subscription may open the existing source editor.",
                source.contains("val target = savedSource(summary) val subscribed = target != null")
                        && source.contains("if (target != null) { openExistingSource(summary, target.url) } else { onPick(summary) }")
                        && source.contains("hostsSourceDao.getByUrl(url).orElse(null)?.let(::RemovalTarget)")
                        && source.contains("if (existing != target || savedSource(summary) != target)"));
        assertTrue("Existing source edit must pass SourceEditActivity.SOURCE_ID.",
                source.contains("intent.putExtra(SourceEditActivity.SOURCE_ID"));
        assertFalse("Rows must not always launch add-source flow.",
                source.contains("holder.itemView.setOnClickListener { onPick(summary) }"));
    }

    @Test
    public void filterListsSingleSubscribePersistsProvenanceAndIgnoresEmptyNegativeCache()
            throws Exception {
        String source = directorySource();

        assertTrue("Single subscribe must normalize worker negative-cache empty URLs to no URL.",
                source.contains("normalizeCachedUrl(prefs.getString(KEY_URL_PREFIX + id, null)) ?: return null")
                        && source.contains("url?.trim { it <= ' ' }?.takeIf(FilterListCompatibility::isUsableDownloadUrl)"));
        assertTrue("Single subscribe must persist FilterLists metadata on direct row insert.",
                source.contains("FilterListsSourceMetadata.apply( source, summary.id, summary.name, "
                        + "summary.syntaxIds, summary.tagIds, summary.languageIds, url, )"));
        String insert = section(source, "hostsSourceDao.insert(source)", "SourceUpdateService.enqueueUpdateNow(appContext)");
        assertTrue("INSERT IGNORE on an existing manual URL must not report a new subscription.",
                insert.contains("hostsSourceDao.getByUrl(url)")
                        && insert.contains("!saved.fromDirectory || saved.listId != summary.id")
                        && insert.contains("R.string.source_edit_duplicate_url")
                        && insert.contains("return@execute"));
        assertTrue("Add-source flow must carry FilterLists list id.",
                source.contains("SourceEditActivity.EXTRA_FILTER_LIST_ID"));
        assertTrue("Add-source flow must carry FilterLists directory name.",
                source.contains("SourceEditActivity.EXTRA_FILTER_LIST_NAME"));
        assertTrue("Add-source flow must carry FilterLists syntax ids.",
                source.contains("SourceEditActivity.EXTRA_FILTER_LIST_SYNTAX_IDS"));
        assertTrue("Add-source flow must carry FilterLists tag ids.",
                source.contains("SourceEditActivity.EXTRA_FILTER_LIST_TAG_IDS"));
        assertTrue("Add-source flow must carry FilterLists language ids.",
                source.contains("SourceEditActivity.EXTRA_FILTER_LIST_LANGUAGE_IDS"));
        assertTrue("Add-source flow must carry selected download URL.",
                source.contains("SourceEditActivity.EXTRA_FILTER_LIST_SELECTED_URL"));
    }

    @Test
    public void sourceEditPreservesFilterListsProvenanceWhenUrlIsUnchanged()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/source/SourceEditActivity.kt")
                .replaceAll("\\s+", " ");

        assertTrue("Source edit must accept FilterLists provenance extras from Discover.",
                source.contains("intent.getIntExtra(EXTRA_FILTER_LIST_ID, 0)"));
        assertTrue("Source edit must accept FilterLists tag provenance extras from Discover.",
                source.contains("intent.getIntArrayExtra(EXTRA_FILTER_LIST_TAG_IDS)"));
        assertTrue("Source edit must accept FilterLists language provenance extras from Discover.",
                source.contains("intent.getIntArrayExtra(EXTRA_FILTER_LIST_LANGUAGE_IDS)"));
        assertTrue("Only an unchanged directory URL may retain FilterLists provenance on first save.",
                source.contains("FilterListsSourceMetadata.apply( source, initialFilterListId,")
                        && source.contains("initialFilterListId > 0 && url == initialFilterListSelectedUrl")
                        && source.contains("intent.getStringExtra(EXTRA_FILTER_LIST_SELECTED_URL) "
                                + "?: intent.getStringExtra(EXTRA_INITIAL_URL)"));
        assertTrue("Only an unchanged source with consistent directory provenance may retain its metadata.",
                source.contains("else if (editing && current != null && "
                        + "DirectoryRemoval.hasConsistentProvenance(current) && url == current.url) { "
                        + "FilterListsSourceMetadata.copy(current, source)"));
    }

    @Test
    public void filterListsBulkActionsSeparateSelectedAndAllDirectoryScopes()
            throws Exception {
        String source = directorySource();
        String subscribe = section(source, "private fun subscribeAll(", "private fun confirmUnsubscribeAll(");
        String remove = section(source, "private fun unsubscribeAll(", "private fun showPreparing(");

        assertTrue("Bulk subscribe worker must receive an explicit scope.",
                subscribe.contains("FilterListsSubscribeAllWorker.buildScopeInput("));
        assertTrue("Selected subscribe must pass exact checked row ids.",
                subscribe.contains("val selectedIds = if (allDirectory) null else getSelectedIdsForBulkScope()")
                        && subscribe.contains("buildScopeInput(query, tagId, languageId, safeOnly, selectedIds)")
                        && subscribe.contains("buildPersistedScopeInput(appContext, safeOnly, selectedIds)")
                        && source.contains("filtered.filter { it.id in selectedListIds }")
                        && source.contains("IntArray(selected.size) { selected[it].id }"));
        assertTrue("All-directory subscribe must clear text, tag, language, and id filters.",
                subscribe.contains("if (allDirectory) null else getCurrentSearchQuery()")
                        && subscribe.contains("if (allDirectory) 0 else filters.tagId")
                        && subscribe.contains("if (allDirectory) 0 else filters.languageId")
                        && subscribe.contains("!allDirectory && filters.compatibleOnly"));
        assertTrue("Subscribe confirmation must count the selected scope for that command.",
                source.contains("val scope = if (allDirectory) all else getSelectedSummariesForBulkScope()")
                        && source.contains("val safeCount = countCompatible(scope)"));
        assertTrue("Selected bulk actions must stay responsive for checked rows.",
                source.contains("filterlistsSubscribeVisibleButton.isEnabled = !busy && hasSelection")
                        && source.contains("filterlistsRemoveVisibleButton.isEnabled = !busy && hasSelection"));
        assertTrue("All-directory bulk action state must resolve all rows against their owners.",
                source.contains("FilterListsSubscriptionState.resolve(all, ::getSourceUrlForFilterListId, subscriptions.byUrl.keys)"));
        assertTrue("Selected unsubscribe must remove sources from the checked-row scope.",
                remove.contains("getSelectedSummariesForBulkScope().mapNotNullTo(linkedSetOf(), ::savedSource)")
                        && remove.contains("removals.remove(targets)")
                        && source.contains("confirmed != removalTargets(allDirectory)")
                        && source.contains("removeSubscriptions(confirmed)"));
        assertTrue("All unsubscribe must include every verified source, even outside the visible directory.",
                remove.contains("if (allDirectory) return subscriptions.byUrl.values.toSet()"));
        assertTrue("Bulk subscribe-all must not queue a background job for zero DNS-safe rows.",
                source.contains("R.string.filterlists_no_dns_safe_lists_in_scope"));
        assertTrue("Unsupported selected rows must route to review instead of a dead-end snackbar.",
                source.contains("if (!allDirectory && showUnsupportedSelectionReview(scope))")
                        && source.contains("private fun showUnsupportedSelectionReview")
                        && source.contains("showUnsupportedChoicesDialog(unsupported)"));
        assertTrue("Selected unsubscribe must stay responsive and explain no-op selections.",
                source.contains("selectedScope.none(::isSummarySubscribed)")
                        && source.contains("R.string.filterlists_no_subscribed_selected_lists"));
    }

    @Test
    public void filterListsSubscribedRowsUseDurableSourceMetadataWhenUrlCacheMisses()
            throws Exception {
        String source = directorySource();

        String removal = readRepoFile("app/src/main/kotlin/org/adaway/ui/discover/DirectoryRemoval.kt")
                .replaceAll("\\s+", " ");
        assertTrue("Room membership must be indexed by the source's own FilterLists ID.",
                source.contains("DirectorySubscriptions(snapshot.map(::RemovalTarget))")
                        && removal.contains("row.id, row.url, row.filterListId, row.filterListSelectedUrl")
                        && removal.contains("rows.filter { it.fromDirectory }.associateBy { it.url }")
                        && removal.contains("byUrl.values.associateBy { it.listId }"));
        assertTrue("A URL alone or stale selected URL must never convey ownership.",
                removal.contains("(listId ?: 0) > 0")
                        && removal.contains("selectedUrl.isNullOrBlank() || selectedUrl == url"));
        assertTrue("Rows, filters and removals must use the same durable identity.",
                source.contains("isSummarySubscribed(summary: ListSummary): Boolean = savedSource(summary) != null")
                        && source.contains("savedSource(summary: ListSummary): RemovalTarget? = subscriptions[summary.id]")
                        && source.contains("getSourceUrlForFilterListId(id: Int): String? = subscriptions[id]?.url")
                        && source.contains("getCachedUrlForId(appContext, summary.id) ?: run"));
        assertFalse("A cached URL must not decide row membership.",
                section(source, "private inner class Adapter", "companion object").contains("getCachedUrlForId"));
    }

    @Test
    public void bothDiscoverRemovalPathsShareTheLeasedTransactionAndPostCommitRebuild() throws Exception {
        String dir = "app/src/main/kotlin/org/adaway/ui/discover/";
        String catalog = readRepoFile(dir + "DiscoverCatalogFragment.kt");
        String model = readRepoFile(dir + "DirectoryRemovalViewModel.kt").replaceAll("\\s+", " ");
        String removal = readRepoFile(dir + "DirectoryRemoval.kt").replaceAll("\\s+", " ");
        assertTrue("Catalog must not delete a source obtained only by URL.",
                catalog.contains("val target = subscriptions.byUrl[url]")
                        && catalog.contains("removals.remove(setOf(target))")
                        && !catalog.contains("hostsSourceDao.delete("));
        String leased = section(model, "lease.use {", "} catch (_: HostErrorException)");
        assertTrue("The shared operation lease must wrap both the complete mutation and the local rebuild retry.",
                model.contains("app.getSourceOperations().tryAcquire()")
                        && leased.contains("DirectoryRemoval.remove(app, targets)")
                        && leased.contains("model.runSourceMutation { model.syncHostEntries() }")
                        && model.contains("lease.close()")
                        && removal.contains("model.runSourceMutation {"));
        String committed = section(removal, "delete(AppDatabase.getInstance(app), targets)", "model.syncHostEntries()");
        assertTrue("The transaction must check the reviewed identity and invalidate materialized rows.",
                removal.contains("database.runInTransaction")
                        && removal.contains("!target.fromDirectory || target != RemovalTarget(source)")
                        && removal.contains("invalidateMaterializedRuntimeCaches()"));
        assertTrue("Do not wait for a successful rebuild to invalidate VPN, checkpoint root or retire schedules.",
                committed.contains("app.invalidateVpnRulesCache()")
                        && committed.contains("recordRootRemoval(")
                        && committed.contains("clearSchedules(app, targets)"));
    }

    @Test
    public void filterListsCancellationKeepsDurableStoppingAndCancelledStates()
            throws Exception {
        String source = directorySource();

        assertTrue("Cancel must persist a stopping state across WorkManager observer updates.",
                source.contains("KEY_SUBSCRIBE_ALL_STOPPING"));
        assertTrue("Running observer must display stopping copy while cancellation is pending.",
                source.contains("filterlists_subscribe_all_stopping"));
        assertTrue("WorkManager CANCELLED state must produce a cancelled summary even with no output.",
                source.contains("info.state == WorkInfo.State.CANCELLED"));
        assertTrue("Zero-output cancelled work must keep a visible cancelled status.",
                source.contains("return if (cancelled) getString(R.string.filterlists_subscribe_all_cancelled) else null"));
    }

    @Test
    public void filterListsBulkReviewDetailsUsePersistedOutcomeLedger()
            throws Exception {
        String source = directorySource();
        String layout = readRepoFile(
                "app/src/main/res/layout/fragment_discover_filterlists.xml");

        assertTrue("Bulk review details must expose an explicit action.",
                layout.contains("filterlistsReviewLastRunButton"));
        assertTrue("Bulk no-URL retry must expose an explicit action.",
                layout.contains("filterlistsRetryLastRunButton"));
        assertTrue("Bulk unsupported review must expose an explicit action.",
                layout.contains("filterlistsReviewUnsupportedButton"));
        assertTrue("Review action must be wired to the last-run details dialog.",
                source.contains("filterlistsReviewLastRunButton.setOnClickListener"));
        assertTrue("Retry action must be wired to last-run no-URL retry.",
                source.contains("filterlistsRetryLastRunButton.setOnClickListener"));
        assertTrue("Unsupported review action must be wired to the last-run ledger.",
                source.contains("filterlistsReviewUnsupportedButton.setOnClickListener"));
        assertTrue("Review action must read the durable worker outcome ledger.",
                source.contains("FilterListsSubscribeAllWorker.KEY_LAST_RUN_OUTCOMES"));
        assertTrue("Review action must only show when persisted review items exist.",
                source.contains("FilterListsSubscribeAllWorker.KEY_LAST_RUN_REVIEW_COUNT"));
        assertTrue("Dialog formatting must cap rendered rows for large runs.",
                source.contains("MAX_LAST_RUN_DIALOG_ROWS"));
        assertTrue("Retry must tell the worker to bypass missing URL markers.",
                source.contains(".putBoolean(FilterListsSubscribeAllWorker.INPUT_RETRY_NO_URL, true)"));
        assertFalse("Retry must not erase newer successful lookups.",
                source.contains("editor.remove(KEY_URL_PREFIX + id)"));
        assertTrue("Retry must requeue the worker with an explicit list-id scope.",
                source.contains("FilterListsSubscribeAllWorker.buildScopeInput(null, 0, 0, false, retryIds)"));
        assertTrue("Unsupported review must parse unsupported outcomes from the same ledger.",
                source.contains("parseUnsupportedIds(outcomes)"));
    }

    @Test
    public void filterListsBulkReviewFormatterRendersReadableOutcomes() {
        String ledger = "SUBSCRIBED\t10\tSafe hosts\thttps://safe.test/hosts.txt\n"
                + "ALREADY\t11\tExisting\thttps://existing.test/hosts.txt\n"
                + "SKIPPED_NO_URL\t12\tNo URL\t\n"
                + "SKIPPED_UNSUPPORTED\t13\tBrowser rules\t\n"
                + "SKIPPED_CONFLICT\t14\tPersonal URL\t";

        assertEquals("Cancelled\n\n"
                        + "Added - Safe hosts\n"
                        + "https://safe.test/hosts.txt\n"
                        + "Already - Existing\n"
                        + "https://existing.test/hosts.txt\n"
                        + "No URL - No URL\n"
                        + "Unsupported - Browser rules\n"
                        + "Source changed or URL in use - Personal URL",
                DiscoverFilterListsFragment.formatLastRunReviewMessage(ledger, 5, true));
    }

    @Test
    public void filterListsBulkRetryParserKeepsOnlyUniqueNoUrlIds() {
        String ledger = "SUBSCRIBED\t10\tSafe hosts\thttps://safe.test/hosts.txt\n"
                + "SKIPPED_NO_URL\t12\tNo URL\t\n"
                + "SKIPPED_UNSUPPORTED\t13\tBrowser rules\t\n"
                + "SKIPPED_NO_URL\t12\tNo URL duplicate\t\n"
                + "SKIPPED_NO_URL\t0\tUnknown\t\n"
                + "SKIPPED_NO_URL\tbad\tBad\t\n"
                + "SKIPPED_NO_URL\t14\tNo URL 2\t";

        assertArrayEquals(new int[]{12, 14},
                DiscoverFilterListsFragment.parseRetryableNoUrlIds(ledger));
    }

    @Test
    public void filterListsUnsupportedRowsOpenManualReviewInsteadOfDeadEndSnackbar()
            throws Exception {
        String source = directorySource();
        String strings = readRepoFile(
                "app/src/main/res/values/strings_filter_catalog.xml");

        assertTrue("Unsupported rows must open a manual-review dialog.",
                source.contains("showUnsupportedReviewDialog(summary)"));
        assertTrue("Manual review must resolve FilterLists details before offering a URL.",
                source.contains("api.getListDetails(summary.id)"));
        assertTrue("Manual review must keep the compatibility warning visible.",
                source.contains("filterlists_review_unsupported_message"));
        assertTrue("Manual review must show exact capability/skipped-semantics detail.",
                source.contains("FilterListCompatibility.disclosure(summary.syntaxIds)")
                        && source.contains("getString(support.detail),"));
        assertTrue("Manual add must remain an explicit dialog action.",
                source.contains("builder.setPositiveButton(R.string.filterlists_add_manually"));
        assertTrue("Manual add must still route through the normal source editor.",
                source.contains("filterlists_add_manually) { _, _ -> openSourceEditForFilterList(summary, label, url)"));
        assertFalse("Unsupported row tap must not be only a dead-end snackbar.",
                source.contains("filterlists_manual_review_required"));
        assertTrue("Unsupported review copy must keep the safety boundary on bulk subscribe.",
                strings.contains("bulk subscribe skips it by default"));
    }

    @Test
    public void filterListsSingleToggleCanSubscribeLimitedSupportRows()
            throws Exception {
        String source = directorySource();

        String method = section(source, "private fun updateSubscription(", "private fun confirmSubscribeAll(");

        assertTrue("Single-list toggle must still resolve the FilterLists direct URL.",
                method.contains("api.getListDetails(summary.id)") && method.contains("details.pickBestDownloadUrl()"));
        assertTrue("Single-list toggle must insert a normal enabled source.",
                method.contains("source.isEnabled = true") && method.contains("hostsSourceDao.insert(source)") &&
                        method.contains("SourceUpdateService.enqueueUpdateNow(appContext)"));
        assertFalse("Single-list toggle must not be blocked by the bulk-safe compatibility gate.",
                method.contains("isAdAwayCompatible(") || method.contains("isBulkSafe("));
        assertFalse("Single-list toggle must not bounce the user to manual review.",
                method.contains("filterlists_manual_review_required") || method.contains("showUnsupportedReviewDialog"));
        assertTrue("Row switches must remain available for explicit single-list subscription.",
                source.contains("holder.switchView.isEnabled = !removalRunning"));
        assertFalse("Row switches must not be disabled just because bulk subscribe skips a syntax.",
                source.contains("holder.switchView.isEnabled = subscribed || compatible"));
    }

    @Test
    public void filterListsRowsExposeCapabilityDisclosure()
            throws Exception {
        String source = directorySource();
        String layout = readRepoFile(
                "app/src/main/res/layout/filterlists_import_item.xml");

        assertTrue("Rows must show capability detail, not only raw syntax names.",
                source.contains("formatDescriptionWithCapabilities(summary.description, capabilitySummary)"));
        assertTrue("Rows must include capability detail in accessibility copy.",
                source.contains("R.string.filterlists_source_row_description, summary.name, \"$rowState. $capabilitySummary\""));
        assertTrue("Limited-support rows must show status copy.",
                source.contains("else -> getString(support.status)")
                        && source.contains("holder.status.isVisible = current || subscribed || !compatible"));
        String descriptionView = xmlTagById(layout, "filterlistsItemDesc");
        assertFalse("Capability disclosure must wrap instead of clipping the description.",
                descriptionView.contains("android:maxLines="));
        assertFalse("Capability disclosure must not ellipsize support detail.",
                descriptionView.contains("android:ellipsize="));
    }

    @Test
    public void filterListIdentityAndFormatWrapWithoutTruncation() throws Exception {
        String layout = readRepoFile(
                "app/src/main/res/layout/filterlists_import_item.xml");
        for (String id : new String[]{"filterlistsItemName", "filterlistsItemSyntax"}) {
            String view = xmlTagById(layout, id);
            assertTrue("Filter identity must have flexible height: " + id,
                    view.contains("android:layout_height=\"wrap_content\""));
            assertFalse("Filter identity must wrap: " + id, view.contains("android:maxLines="));
            assertFalse("Filter identity must remain readable: " + id,
                    view.contains("android:ellipsize="));
        }
    }

    @Test
    public void filterListsBulkUnsupportedParserKeepsOnlyUniqueUnsupportedIds() {
        String ledger = "SUBSCRIBED\t10\tSafe hosts\thttps://safe.test/hosts.txt\n"
                + "SKIPPED_NO_URL\t12\tNo URL\t\n"
                + "SKIPPED_UNSUPPORTED\t13\tBrowser rules\t\n"
                + "SKIPPED_UNSUPPORTED\t13\tBrowser rules duplicate\t\n"
                + "SKIPPED_UNSUPPORTED\t0\tUnknown\t\n"
                + "SKIPPED_UNSUPPORTED\tbad\tBad\t\n"
                + "SKIPPED_UNSUPPORTED\t15\tBrowser rules 2\t";

        assertArrayEquals(new int[]{13, 15},
                DiscoverFilterListsFragment.parseUnsupportedIds(ledger));
    }

    private static String directorySource() throws Exception {
        return readRepoFile("app/src/main/kotlin/org/adaway/ui/discover/DiscoverFilterListsFragment.kt")
                .replaceAll("\\s+", " ");
    }

    private static String section(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        assertTrue("Missing section: " + start, from >= 0 && to > from);
        return source.substring(from, to);
    }

    private static String readRepoFile(String relativePath) throws Exception {
        Path cwd = Paths.get("").toAbsolutePath();
        Path repo = Files.isDirectory(cwd.resolve("app")) ? cwd : cwd.getParent();
        return normalizeLineEndings(new String(Files.readAllBytes(repo.resolve(relativePath)),
                StandardCharsets.UTF_8));
    }

    private static String normalizeLineEndings(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String xmlTagById(String layout, String id) {
        String needle = "android:id=\"@+id/" + id + "\"";
        int idIndex = layout.indexOf(needle);
        assertTrue("Expected layout to contain " + needle, idIndex >= 0);
        int tagStart = layout.lastIndexOf("<", idIndex);
        int tagEnd = layout.indexOf("/>", idIndex);
        assertTrue("Expected " + id + " to be declared in a self-closing XML tag",
                tagStart >= 0 && tagEnd > idIndex);
        return layout.substring(tagStart, tagEnd);
    }
}
