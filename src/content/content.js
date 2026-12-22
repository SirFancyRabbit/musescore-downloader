import browser from 'webextension-polyfill';
import Printer from "pdfmake";
import pdfFonts from 'pdfmake/build/vfs_fonts';
import {getMediaUrlWithAlgorithm} from "./tokenAlgorithm";
import {getMediaUrlWithScrape} from "./scrape";
import {capitalizeFirstLetter} from "../modules/utils";

let abortController;

let isInitFunctionOver = false;
let isOnMobile = false;
let firstImage = '';
let scoreUrl = '';
let scoreName = '';
let scoreComposer = '';
export let scoreId = '';
export let scorePagesSum = 0;
let latestProgressMessage = null;
let isTokenAlgorithmAvailable = true;
let pdfFile = null;

Printer.vfs = pdfFonts.vfs;

const setScoreProps = async () => {
  isOnMobile = window.innerWidth < 960;
  const scripts = document.querySelectorAll('script[type="application/ld+json"]');

  for (const script of scripts) {
    try {
      const obj = JSON.parse(script.textContent);

      if (obj?.['@type'] !== 'MusicComposition')
        continue;

      if (obj?.thumbnailUrl)
        firstImage = obj.thumbnailUrl;
      if (obj?.composer?.name)
        scoreComposer = obj.composer.name.trim();
      if (obj?.name)
        scoreName = obj.name.trim();
      if (obj?.url) {
        scoreId = obj.url.split('/').pop();
        scoreUrl = obj.url;
      }
    } catch (e) {
    }
  }

  if (!firstImage || firstImage.includes('score_0.png'))
    setFirstImage();
  if (!scoreComposer)
    setScoreComposer();
  if (!scoreName)
    setScoreName();
  if (!scoreId)
    setScoreId();
  if (!scorePagesSum)
    setScorePagesSum();

  isInitFunctionOver = true;
};

const setFirstImage = () => {
  const svgLinks = document.querySelectorAll('link[type="image/svg+xml"]');
  for (const link of svgLinks) {
    if (link.href.includes('score_0.svg')) {
      firstImage = link.href;
      return;
    }
  }

  const pngLinks = document.querySelectorAll('link[type="image/png"]');
  for (const link of pngLinks) {
    if (link.href.includes('score_0.png')) {
      firstImage = link.href;
      return;
    }
  }
};

const setScoreName = () => {
  scoreName = document.querySelector('meta[property="og:title"]')?.content.trim();
};

const setScoreComposer = () => {
  scoreComposer = document.querySelector('meta[property="musescore:composer"]')?.content?.trim();
};

const setScoreId = () => {
  const url =
    document.querySelector('meta[property="al:android:url"]')?.content
    ?? document.querySelector('meta[property="al:ios:url"]')?.content
    ?? document.querySelector('meta[property^="twitter:app:url"]')?.content
    ?? document.querySelector('meta[property="og:url"]')?.content;

  if (url)
    scoreId = url.split('/').pop();
};

const setScorePagesSum = (retries = 0) => {
  if (!!scorePagesSum || retries > 7)
    return;

  const matchPagesNumber1 = document.querySelector('body').outerHTML.match(/\d+ of (\d+) pages/);

  if (matchPagesNumber1) {
    scorePagesSum = Number(matchPagesNumber1[1]);
    return;
  }

  const matchPagesNumber2 = document.querySelector('body').outerHTML.match(/Pages<\/h3><\/th><td><div[\w ="]+>(\d+)</);

  if (matchPagesNumber2) {
    scorePagesSum = Number(matchPagesNumber2[1]);
    return;
  }

  const pagesDivClassName = document.querySelector('#jmuse-scroller-component')?.firstChild?.classList[0];

  if (pagesDivClassName) {
    scorePagesSum = document.querySelectorAll('.' + pagesDivClassName).length;
  }

  if (!scorePagesSum) {
    setTimeout(() => setScorePagesSum(retries + 1), 50);
  }
};

const isScoreIdValid = scoreId => {
  return !!scoreId && Number(scoreId) > 0;
  // return /^\d{7}$/.test(scoreId);
};

const openSheet = async (resolve, reject) => {
  abortController.signal.addEventListener('abort', reject);

  if (pdfFile) {
    await sendMessageToPopup('Opening PDF file', true);

    pdfFile.getBlob(async blob => {
      const blobUrl = URL.createObjectURL(blob);
      // window.open(blobUrl, isOnMobile ? '_self' : '_blank');
      window.open(blobUrl, '_blank');

      await sendMessageToPopup('PDF successfully generated', false, true);
      resolve();
    });
  } else {
    await buildPdf();

    if (pdfFile) {
      await sendMessageToPopup('Opening PDF file', true);

      pdfFile.getBlob(async blob => {
        const blobUrl = URL.createObjectURL(blob);
        // window.open(blobUrl, isOnMobile ? '_self' : '_blank');
        window.open(blobUrl, '_blank');

        await sendMessageToPopup('PDF successfully generated', false, true);
        resolve();
      });
    }
  }
};

const downloadSheet = async (resolve, reject) => {
  abortController.signal.addEventListener('abort', reject);

  const pdfFileName = `${scoreComposer ? scoreComposer + ' - ' : ''}${scoreName}.pdf`;

  if (!pdfFile) {
    await buildPdf();
  }

  if (pdfFile) {
    await sendMessageToPopup('Downloading PDF file', true);

    try {
      if (window.AndroidBridge &&
          typeof window.AndroidBridge.beginPdfDownload === 'function' &&
          typeof window.AndroidBridge.appendPdfDownloadChunk === 'function' &&
          typeof window.AndroidBridge.finishPdfDownload === 'function') {
        // pdfmake 0.2.23 exposes getStream() as a PDFKit readable stream.
        // Stream the PDF straight into Android so large scores do not require a
        // second, full-size Base64 copy in WebView memory.
        await sendMessageToPopup('Preparing PDF stream', true);
        const pdfStream = pdfFile.getStream();
        if (!pdfStream || typeof pdfStream.on !== 'function' || typeof pdfStream.end !== 'function') {
          throw new Error('PDF generator did not provide a readable stream');
        }

        await sendMessageToPopup('Saving PDF to Downloads', true);
        if (!window.AndroidBridge.beginPdfDownload(pdfFileName)) {
          throw new Error('Android could not create the PDF file');
        }

        await new Promise((resolve, reject) => {
          let settled = false;
          let totalBytes = 0;
          let chunkCount = 0;
          const timeout = setTimeout(() => {
            fail(new Error('PDF export timed out while writing to Downloads'));
          }, 180000);

          const cleanup = () => clearTimeout(timeout);
          const fail = error => {
            if (settled) return;
            settled = true;
            cleanup();
            try {
              if (typeof pdfStream.destroy === 'function') pdfStream.destroy();
            } catch (_) {}
            reject(error instanceof Error ? error : new Error(String(error)));
          };

          pdfStream.on('data', chunk => {
            if (settled) return;
            try {
              const bytes = chunk instanceof Uint8Array ? chunk : new Uint8Array(chunk);
              let binary = '';
              for (let i = 0; i < bytes.length; i++) {
                binary += String.fromCharCode(bytes[i]);
              }
              const encodedChunk = btoa(binary);

              if (!window.AndroidBridge.appendPdfDownloadChunk(encodedChunk)) {
                throw new Error('Android could not write a PDF data chunk');
              }

              totalBytes += bytes.length;
              chunkCount++;
              if (chunkCount % 20 === 0) {
                const progress = Math.round(totalBytes / 1024);
                window.AndroidBridge.onProgress(
                  'Saving PDF to Downloads (' + progress + ' KB)',
                  true,
                  false
                );
              }
            } catch (error) {
              fail(error);
            }
          });

          pdfStream.on('end', () => {
            if (settled) return;
            try {
              if (!window.AndroidBridge.finishPdfDownload()) {
                throw new Error('Android could not finish saving the PDF file');
              }
              settled = true;
              cleanup();
              resolve();
            } catch (error) {
              fail(error);
            }
          });

          pdfStream.on('error', fail);

          try {
            pdfStream.end();
          } catch (error) {
            fail(error);
          }
        });
      } else {
        // Keep the regular browser-extension download path unchanged.
        pdfFile.download(pdfFileName);
      }
      await sendMessageToPopup('PDF successfully generated', false, true);
      resolve();
    } catch (e) {
      if (window.AndroidBridge && typeof window.AndroidBridge.cancelPdfDownload === 'function') {
        window.AndroidBridge.cancelPdfDownload();
      }
      await sendMessageToPopup('Failed to download PDF file', false, true);
      reject(e);
    }
  } else {
    await sendMessageToPopup('Failed to generate PDF file', false, true);
    reject(new Error('PDF file generation failed'));
  }
};

const downloadAudio = async (resolve, reject) => {
  abortController.signal.addEventListener('abort', reject);

  await sendMessageToPopup('Retrieving audio link', true);
  const url = await getMediaUrl('mp3');

  if (abortController.signal.aborted)
    return reject();

  if (url) {
    await sendMessageToPopup('Downloading audio', true);
    await downloadFile(url, 'audio');
    resolve();
  } else {
    await sendMessageToPopup('Failed to download audio');
    reject();
  }
};

const downloadMidi = async (resolve, reject) => {
  abortController.signal.addEventListener('abort', reject);

  await sendMessageToPopup('Retrieving midi link', true);
  const url = await getMediaUrl('midi');

  if (abortController.signal.aborted)
    return reject();

  if (url) {
    await sendMessageToPopup('Downloading midi', true);
    await downloadFile(url, 'midi');
    resolve();
  } else {
    await sendMessageToPopup('Failed to download midi');
    reject();
  }
};

export const sendMessageToPopup = async (message, loading = false, reset = false) => {
  latestProgressMessage = loading ? {message, loading} : null;

  browser.runtime.sendMessage({message, loading, reset}).catch(() => null);

  // Android has native progress UI; do not rewrite the host page's body.
  if (isOnMobile && !window.AndroidBridge)
    showMobilePopupMessage(message, loading);
};

const getMediaUrl = async (type, index) => {
  if (abortController.signal.aborted)
    return;

  if (isTokenAlgorithmAvailable) {
    try {
      const url = await getMediaUrlWithAlgorithm(scoreId, type, index);

      if (url)
        return url;
    } catch (e) {
      console.error(e);
    }

    isTokenAlgorithmAvailable = false;
  }

  if (abortController.signal.aborted)
    return;

  return await getMediaUrlWithScrape(scoreId, type, index);
};

const fetchImageUrl = async url => {
  try {
    const response = await fetch(url, {credentials: 'include'});
    if (!response.ok) {
      throw new Error(`Image request failed (${response.status})`);
    }

    const blob = await response.blob();
    const mimeType = (blob.type || '').toLowerCase().split(';')[0];

    if (mimeType === 'image/svg+xml' || mimeType === 'application/svg+xml') {
      return await blob.text();
    }

    if (mimeType === 'application/xml' || mimeType === 'text/xml' ||
        mimeType === 'text/html' || mimeType === 'application/xhtml+xml') {
      throw new Error(`Expected an image but received ${mimeType}`);
    }

    // pdfmake only accepts PNG/JPEG data URLs for raster images. Some MuseScore
    // image endpoints (and Android WebView responses) label image bytes as
    // application/octet-stream, so inspect the actual file signature instead
    // of trusting the response Content-Type.
    const bytes = new Uint8Array(await blob.arrayBuffer());
    const isPng = bytes.length >= 8 &&
      bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e &&
      bytes[3] === 0x47 && bytes[4] === 0x0d && bytes[5] === 0x0a &&
      bytes[6] === 0x1a && bytes[7] === 0x0a;
    const isJpeg = bytes.length >= 3 &&
      bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff;

    if (!isPng && !isJpeg && bytes.length === 0) {
      throw new Error('The image response was empty');
    }

    const sourceType = isPng ? 'image/png' : isJpeg ? 'image/jpeg' : mimeType;
    const imageBlob = new Blob([bytes], {
      type: sourceType && sourceType.startsWith('image/') ? sourceType : 'application/octet-stream'
    });
    const objectUrl = URL.createObjectURL(imageBlob);

    try {
      // Re-encode non-PNG/JPEG formats (for example WebP) as PNG. This also
      // ensures the data passed to pdfmake is a recognised image data URL.
      const dataUrl = await new Promise((resolve, reject) => {
        const image = new Image();
        image.onload = () => {
          try {
            const canvas = document.createElement('canvas');
            canvas.width = image.naturalWidth || image.width;
            canvas.height = image.naturalHeight || image.height;
            if (!canvas.width || !canvas.height) {
              reject(new Error('Downloaded image has invalid dimensions'));
              return;
            }
            const context = canvas.getContext('2d');
            if (!context) {
              reject(new Error('Could not create image canvas'));
              return;
            }
            context.drawImage(image, 0, 0);
            resolve(canvas.toDataURL('image/png'));
          } catch (error) {
            reject(error);
          }
        };
        image.onerror = () => reject(new Error('Downloaded file is not a supported image'));
        image.src = objectUrl;
      });

      // Preserve the original PNG/JPEG bytes where possible; use the PNG
      // canvas output for formats pdfmake cannot decode itself.
      if (isPng || isJpeg) {
        const reader = new FileReader();
        return await new Promise((resolve, reject) => {
          reader.onload = () => resolve(reader.result);
          reader.onerror = reject;
          reader.readAsDataURL(imageBlob);
        });
      }
      return dataUrl;
    } finally {
      URL.revokeObjectURL(objectUrl);
    }
  } catch (error) {
    console.error('[msd] Could not retrieve/convert score image:', error);
    return '';
  }
};

const buildPdf = async () => {
  if (abortController.signal.aborted)
    return;

  await sendMessageToPopup('Retrieving media links', true);

  await sendMessageToPopup(`Retrieving page 1/${scorePagesSum}`, true);

  let firstPage = await fetchImageUrl(firstImage);

  if (/^data:text\/html/.test(firstPage))
    firstPage = await fetchImageUrl(firstImage.replace('.svg', '.png'));

  const sheetImages = [firstPage];

  if (scorePagesSum > 1) {
    for (let i = 0; i < scorePagesSum - 1; i++) {
      if (abortController.signal.aborted)
        return;

      await sendMessageToPopup(`Retrieving page ${i + 2}/${scorePagesSum}`, true);

      const img = await fetchImageUrl(await getMediaUrl('img', i + 1));

      if (img) {
        sheetImages.push(img);
      }
    }
  }

  if (abortController.signal.aborted)
    return;

  await sendMessageToPopup('Generating PDF file', true);
  await generatePDF(sheetImages);
};

const generatePDF = async (pages = []) => {
  if (abortController.signal.aborted)
    return;

  const docContent = [];
  let pageOrientation = 'portrait';
  let size = {width: 575, height: 822};

  if (pages.length > 0) {
    let imageSize = await getImageSize(pages[0]);

    if (!imageSize)
      imageSize = size;

    if (imageSize.width > imageSize.height) {
      pageOrientation = 'landscape';
      [size.width, size.height] = [size.height, size.width];
    }

    await sendMessageToPopup('Parsing pages', true);

    for (const page of pages) {
      if (abortController.signal.aborted)
        return;

      if (/^<svg/.test(page) || /^<\?xml/.test(page)) {
        let svg = new DOMParser().parseFromString(page, "image/svg+xml");
        let imageSize = await getImageSize(page);

        if (!imageSize)
          imageSize = size;

        if (!svg.querySelector('svg')?.getAttribute('viewBox'))
          svg.querySelector('svg')
            .setAttribute('viewBox', `0 0 ${imageSize.width} ${imageSize.height}`);

        let svgString = new XMLSerializer().serializeToString(svg);

        docContent.push({svg: svgString, ...size, alignment: 'center'});
      } else {
        docContent.push({image: page, ...size, alignment: 'center'});
      }
    }
  }

  const docDefinition = {
    content: docContent,
    pageMargins: 0,
    // compress: false,
    pageSize: 'A4',
    pageOrientation,
    info: {
      title: scoreName || '',
      author: scoreComposer || ''
    }
  };

  if (abortController.signal.aborted)
    return;

  await sendMessageToPopup('Building PDF', true);

  pdfFile = new Printer.createPdf(docDefinition);
};

const getImageSize = async image => {
  if (/^<svg/.test(image) || /^<\?xml/.test(image)) {
    const width = image.match(/width="([\d.]+)\w*"/);
    const height = image.match(/height="([\d.]+)\w*"/);

    if (!width || !height)
      return null;

    return {width: Number(width[1]), height: Number(height[1])};
  } else {
    return new Promise(resolve => {
      let i = new Image();
      i.onload = () => resolve({width: i.width, height: i.height});
      i.src = image;
    });
  }
};

const downloadFile = async (url, type) => {
  // window.open(url);
  // window.location.assign(url);

  const fileTypes = {
    audio: 'mp3',
    midi: 'mid'
  };

  try {
    const res = await fetch(url, {credentials: 'include'});

    if (!res.ok) {
      await sendMessageToPopup('Cannot download file', false, true);
      // window.open(url);
      return;
    }

    const blob = await res.blob();
    const blobUrl = window.URL.createObjectURL(blob);

    const link = document.createElement('a');
    link.href = blobUrl;
    link.setAttribute('download', `${scoreComposer ? scoreComposer + ' - ' : ''}${scoreName}.${fileTypes[type]}`);

    const blockingModal = document.querySelector('div[aria-modal="true"]');
    const pageElement = blockingModal || document.body;

    pageElement.appendChild(link);
    link.click();
    pageElement.removeChild(link);

    await sendMessageToPopup(`${capitalizeFirstLetter(type)} successfully downloaded`, false, true);
  } catch (e) {
    window.location.assign(url);
    await sendMessageToPopup('The requested file should be downloaded', false, true);
    // window.open(url);
  }
};

const showMobilePopupMessage = (message, loading) => {
  const wrapperDiv = document.querySelector('.msd-content__wrapper');

  if (wrapperDiv) {
    document.querySelector('.msd-message__text').textContent = message;
    document.querySelector('.msd-btn__fun.msd-btn__single').textContent = loading ? 'Stop' : 'Close';
  } else {
    const messageDocument = `
      <div class='msd-content__wrapper'>
        <div class='msd-content'>
          <div class='msd-message__div'>
            <p class='msd-message__text'>${message}</p>
            <div class='msd-fun__content'>
              <button class='msd-btn__fun msd-btn__single'>${loading ? 'Stop' : 'Close'}</button>
            </div>
          </div>
        </div>
      </div>`;

    document.body.innerHTML += messageDocument;

    const actionButton = document.querySelector('.msd-btn__fun.msd-btn__single');

    actionButton.addEventListener('click', () => {
      if (loading) {
        abortController.abort();
        latestProgressMessage = null;
      }

      document.querySelector('.msd-content__wrapper')?.remove();
    });
  }

  if (!loading) {
    setTimeout(() => {
      document.querySelector('.msd-content__wrapper')?.remove();
    }, 5000);
  }
};

browser.runtime.onMessage.addListener((request, sender, sendResponse) => {
  if (request === 'isConnectionOk') {
    sendResponse(isInitFunctionOver);
    return;
  }

  if (request === 'isScorePage') {
    sendResponse(isScoreIdValid(scoreId));
    return;
  }

  if (request === 'getLatestMessage') {
    sendResponse({latestProgressMessage, isOnMobile});
    return;
  }

  if (request === 'hardStop') {
    abortController.abort();
    latestProgressMessage = null;
    sendResponse(true);
    return;
  }

  if (typeof request === 'string') {
    abortController = new AbortController();

    switch (request) {
      case 'openSheet':
        return new Promise(openSheet);
      case 'downloadSheet':
        return new Promise(downloadSheet);
      case 'downloadAudio':
        return new Promise(downloadAudio);
      case 'downloadMidi':
        return new Promise(downloadMidi);
    }
  }
});

const watchAndroidSpaNavigation = () => {
  if (!window.AndroidBridge || window.__msdAndroidRouteWatcher)
    return;

  window.__msdAndroidRouteWatcher = true;
  let lastUrl = window.location.href;

  const refreshForCurrentRoute = () => {
    setTimeout(async () => {
      if (window.location.href === lastUrl)
        return;

      lastUrl = window.location.href;
      firstImage = '';
      scoreUrl = '';
      scoreName = '';
      scoreComposer = '';
      scoreId = '';
      scorePagesSum = 0;
      pdfFile = null;
      isInitFunctionOver = false;

      const retryReadScore = async attempt => {
        await setScoreProps();
        if (!isScoreIdValid(scoreId) && attempt < 10) {
          setTimeout(() => retryReadScore(attempt + 1), 200);
        }
      };
      retryReadScore(0);
    }, 500);
  };

  for (const method of ['pushState', 'replaceState']) {
    const original = history[method].bind(history);
    history[method] = (...args) => {
      const result = original(...args);
      refreshForCurrentRoute();
      return result;
    };
  }
  window.addEventListener('popstate', refreshForCurrentRoute);
};

if (window) {
  // The Android app injects this bundle after WebView's onPageFinished callback,
  // so the page load event may already have fired.
  if (document.readyState === 'complete') {
    setTimeout(() => {
      setScoreProps();
      watchAndroidSpaNavigation();
    }, 0);
  } else {
    window.addEventListener('load', () => {
      setScoreProps();
      watchAndroidSpaNavigation();
    }, {once: true});
  }
}
