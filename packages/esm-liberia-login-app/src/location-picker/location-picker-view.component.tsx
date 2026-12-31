import React, { useCallback, useEffect, useId, useMemo, useState } from 'react';
import { Button, Checkbox, InlineLoading } from '@carbon/react';
import { useLocation, type Location, useNavigate, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  getCoreTranslation,
  LocationPicker,
  navigate,
  setSessionLocation,
  useConfig,
  useConnectivity,
  useSession,
  WarningIcon,
} from '@openmrs/esm-framework';
import { useDefaultLocation, useLocationCount } from './location-picker.resource';
import FacilityPicker from './facility-picker.component';
import { useFacilities } from './facility-picker.resource';
import type { ConfigSchema } from '../config-schema';
import { pageOfApp, returnPage, type ReturnState } from '../return-address/return-address';
import styles from './location-picker.scss';

interface LocationPickerProps {
  hideWelcomeMessage?: boolean;
  currentLocationUuid?: string;
}

const LocationPickerView: React.FC<LocationPickerProps> = ({ hideWelcomeMessage, currentLocationUuid }) => {
  const { t } = useTranslation();
  const config = useConfig<ConfigSchema>();
  const { chooseLocation } = config;
  const isLoginEnabled = useConnectivity();
  const [searchParams] = useSearchParams();
  const checkboxId = useId();
  const isUpdateFlow = useMemo(() => searchParams.get('update') === 'true', [searchParams]);
  const { defaultLocation, updateDefaultLocation, savePreference, setSavePreference } =
    useDefaultLocation(isUpdateFlow);
  const {
    isLoading: isLoadingLocationCount,
    locationCount,
    firstLocation,
  } = useLocationCount(chooseLocation.useLoginLocationTag, chooseLocation.locationTag);

  const { user, sessionLocation } = useSession();
  const { currentUser, userProperties } = useMemo(
    () => ({
      currentUser: user?.display,
      userProperties: user?.userProperties,
    }),
    [user],
  );

  const hasNoLocations = !isLoadingLocationCount && locationCount === 0;

  // With a locationTag, only a tagged facility may be chosen: a saved default or a session
  // location outside that list is ignored rather than logged into or submitted. Without one,
  // useFacilities fetches nothing and the saved default is used as before.
  const { facilities, isLoading: isLoadingFacilities } = useFacilities(
    chooseLocation.locationTag,
    chooseLocation.mflCodeAttributeTypeUuid,
  );
  const isChoosable = useCallback(
    (locationUuid?: string) =>
      !chooseLocation.locationTag || facilities.some((facility) => facility.uuid === locationUuid),
    [chooseLocation.locationTag, facilities],
  );
  const isUsable = useCallback(
    (locationUuid?: string) => !chooseLocation.locationTag || (!isLoadingFacilities && isChoosable(locationUuid)),
    [chooseLocation.locationTag, isLoadingFacilities, isChoosable],
  );
  const usableDefaultLocation =
    chooseLocation.locationTag && (isLoadingFacilities || !isChoosable(defaultLocation)) ? null : defaultLocation;

  const [activeLocation, setActiveLocation] = useState(() => {
    if (currentLocationUuid && hideWelcomeMessage) {
      return currentLocationUuid;
    }
    return sessionLocation?.uuid ?? defaultLocation;
  });

  const [isSubmitting, setIsSubmitting] = useState(false);

  // In the tagged flow a location counts as chosen only once the tagged list has loaded and holds it.
  const chosenLocation = isUsable(activeLocation) ? activeLocation : undefined;

  useEffect(() => {
    if (chooseLocation.locationTag && !isLoadingFacilities && activeLocation && !isChoosable(activeLocation)) {
      setActiveLocation(undefined);
    }
  }, [chooseLocation.locationTag, isLoadingFacilities, activeLocation, isChoosable]);

  // The entry of this page stays in the history of the tab with the user it was opened for.
  const { pathname, search, state } = useLocation() as Omit<Location, 'state'> & { state: ReturnState | null };
  const navigateRoute = useNavigate();
  const userUuid = user?.uuid;
  const owner = state?.owner;
  useEffect(() => {
    if (userUuid && !owner) {
      navigateRoute(pathname + search, { replace: true, state: { ...state, owner: userUuid } });
    }
  }, [navigateRoute, owner, pathname, search, state, userUuid]);

  const changeLocation = useCallback(
    (locationUuid?: string, saveUserPreference?: boolean) => {
      setIsSubmitting(true);

      const isOwn = !owner || owner === userUuid;
      const page =
        returnPage({ ...state, owner: isOwn ? userUuid : owner }, userUuid) ??
        (isOwn ? pageOfApp(searchParams.get('returnToUrl')) : undefined);

      const sessionDefined = setSessionLocation(locationUuid, new AbortController());

      updateDefaultLocation(locationUuid, saveUserPreference);
      sessionDefined.then(() => {
        navigate({ to: page ? `\${openmrsSpaBase}${page}` : config.links.loginSuccess });
      });
    },
    [config.links.loginSuccess, owner, searchParams, state, updateDefaultLocation, userUuid],
  );

  // Handle cases where the location picker is disabled or there is only one location.
  useEffect(() => {
    if (isLoadingLocationCount) return;

    if (locationCount === 1 || (!chooseLocation.enabled && locationCount > 0)) {
      if (firstLocation?.resource?.id) {
        changeLocation(firstLocation.resource.id, true);
      } else {
        console.error('Expected location data is missing', { firstLocation, locationCount });
      }
    }
  }, [locationCount, isLoadingLocationCount]);

  // Handle cases where the login location is present in the userProperties.
  useEffect(() => {
    if (isUpdateFlow) {
      return;
    }
    if (usableDefaultLocation && !isSubmitting) {
      setActiveLocation(usableDefaultLocation);
      changeLocation(usableDefaultLocation, true);
    }
  }, [changeLocation, isSubmitting, usableDefaultLocation, isUpdateFlow]);

  const handleSubmit = useCallback(
    (evt: React.FormEvent<HTMLFormElement>) => {
      evt.preventDefault();

      if (!chosenLocation) {
        return;
      }

      changeLocation(chosenLocation, savePreference);
    },
    [chosenLocation, changeLocation, savePreference],
  );

  return (
    <div className={styles.locationPickerContainer}>
      <form onSubmit={handleSubmit}>
        <div className={styles.locationCard}>
          <div className={styles.paddedContainer}>
            {hasNoLocations ? (
              <div className={styles.emptyStateContainer} role="status">
                <WarningIcon className={styles.emptyStateIcon} size={24} />
                <p className={styles.emptyStateTitle}>{t('noLoginLocations', 'No login locations configured')}</p>
                <p className={styles.emptyStateMessage}>
                  {t(
                    'noLoginLocationsMessage',
                    'This installation has no login locations configured. Please contact your system administrator.',
                  )}
                </p>
              </div>
            ) : (
              <>
                <p className={styles.welcomeTitle}>
                  {t('welcome', 'Welcome')} {currentUser}
                </p>
                <p className={styles.welcomeMessage}>
                  {t(
                    'selectYourLocation',
                    'Select your location from the list below. Use the search bar to find your location.',
                  )}
                </p>
              </>
            )}
          </div>
          {!hasNoLocations && (
            <>
              {chooseLocation.locationTag ? (
                <FacilityPicker
                  locationTag={chooseLocation.locationTag}
                  mflCodeAttributeTypeUuid={chooseLocation.mflCodeAttributeTypeUuid}
                  maxResults={chooseLocation.locationsPerRequest}
                  selectedLocationUuid={activeLocation}
                  defaultLocationUuid={userProperties.defaultLocation}
                  onChange={setActiveLocation}
                />
              ) : (
                <LocationPicker
                  selectedLocationUuid={activeLocation}
                  defaultLocationUuid={userProperties.defaultLocation}
                  locationTag={chooseLocation.useLoginLocationTag && 'Login Location'}
                  onChange={(locationUuid) => setActiveLocation(locationUuid)}
                />
              )}
              <div className={styles.footerContainer}>
                <Checkbox
                  className={styles.savePreferenceCheckbox}
                  checked={savePreference}
                  id={checkboxId}
                  labelText={t('rememberLocationForFutureLogins', 'Remember my location for future logins')}
                  onChange={(_, { checked }) => setSavePreference(checked)}
                />
                <Button
                  className={styles.confirmButton}
                  kind="primary"
                  type="submit"
                  disabled={!chosenLocation || !isLoginEnabled || isSubmitting}
                >
                  {isSubmitting ? (
                    <InlineLoading className={styles.loader} description={t('submitting', 'Submitting')} />
                  ) : (
                    <span>{getCoreTranslation('confirm')}</span>
                  )}
                </Button>
              </div>
            </>
          )}
        </div>
      </form>
    </div>
  );
};

export default LocationPickerView;
