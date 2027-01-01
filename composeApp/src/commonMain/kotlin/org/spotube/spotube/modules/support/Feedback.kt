package org.spotube.spotube.modules.support

import org.spotube.spotube.core.webview.WebViewController
import org.spotube.spotube.openUrlInBrowser

private const val FEEDBACK_FORM_URL = "https://forms.gle/pQkFEkqARPpX3pg3A"
private const val FEEDBACK_SHEET_URL =
    "https://docs.google.com/spreadsheets/d/1rxsiolU_QPiRp9Yy4T52tl52bjRBuly5_dzXDhq8fmk/edit?usp=sharing"

/** Google Forms ends up on `.../formResponse` after a submit. */
private const val FEEDBACK_SUBMITTED_URL_MARKER = "formResponse"

/** Not a plugin: only gives the feedback page its own web data folder on desktop. */
private const val FEEDBACK_WEBVIEW_OWNER = "spotube-feedback"

/** Opens the request/complaint form in the in-app browser; it closes itself a few seconds after a submit. */
fun openFeedbackForm(webViewController: WebViewController) {
    webViewController.navigateTo(
        FEEDBACK_FORM_URL, FEEDBACK_WEBVIEW_OWNER, completionUrlMarker = FEEDBACK_SUBMITTED_URL_MARKER)
}

/** The sheet where everyone can follow the requests and complaints. */
fun openFeedbackSheet() = openUrlInBrowser(FEEDBACK_SHEET_URL)
