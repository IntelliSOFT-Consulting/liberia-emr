import { type TFunction } from 'i18next';
import { type Stopped } from './two-factor-auth.resource';

const time = (at: number) => new Date(at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });

/** Nothing for `required`: then the page only asks. */
export function outcomeMessage(t: TFunction, { outcome, minutes, serverTime }: Stopped): string | undefined {
  switch (outcome) {
    case 'required':
      return undefined;
    case 'wrong':
      return t('codeWrong', 'This code is not right. Enter the one that the app shows now.');
    case 'late':
      return t(
        'codeLate',
        'This code was right at another time. Enter the one that the app shows now. If that is refused too, a clock is wrong: the server shows {{time}}. Set the phone to the time of the network, or tell your administrator.',
        { time: time(serverTime ?? Date.now()) },
      );
    case 'used':
      return t('codeUsed', 'This code was used already. Wait until the app shows the next one.');
    case 'locked':
      return t('codeLocked', 'Too many wrong codes. Try again in {{minutes}} minutes.', { minutes: minutes ?? 5 });
    case 'passwordRequired':
    case 'passwordWrong':
      return t('passwordNotRight', 'This is not your password. Try again.');
    case 'signedOut':
      return t('signedOutByPasswords', 'Too many wrong passwords. Log in again.');
    case 'expired':
      return t('setupExpired', 'This took too long. Start again with a new QR code.');
    default:
      return t(
        'codeUnavailable',
        'The server cannot check codes at the moment. Use a recovery code, or tell your administrator.',
      );
  }
}
